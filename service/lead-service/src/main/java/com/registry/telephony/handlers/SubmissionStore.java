package com.registry.telephony.handlers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.ServicePayloadMapper.RecordingPolicy;
import com.registry.telephony.persistence.CallLeadIngestLog;
import com.registry.telephony.persistence.CallLeadIngestLogRepository;
import com.registry.telephony.persistence.CallLeadProcessingStatus;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Small database transactions claim work; no remote HTTP request runs under a row lock. */
@Service
public class SubmissionStore {
  private final CallLeadIngestLogRepository repository;
  private final ObjectMapper mapper;
  private final SubmissionPayloadFactory payloads;
  private final TransactionTemplate transactions;

  public SubmissionStore(
      CallLeadIngestLogRepository repository,
      ObjectMapper mapper,
      SubmissionPayloadFactory payloads,
      @Qualifier("telephonyTransactionTemplate") TransactionTemplate transactions) {
    this.repository = repository;
    this.mapper = mapper;
    this.payloads = payloads;
    this.transactions = transactions;
  }

  public CallLeadIngestLog register(CallEventRequest event, RecordingPolicy recordingPolicy) {
    for (int attempt = 0; ; attempt++) {
      try {
        return transactions.execute(
            tx -> {
              CallLeadIngestLog row = repository.lockByKey(event.getUniqueId()).orElse(null);
              if (row != null) {
                if (row.getSubmissionType() != null
                    && (!Objects.equals(row.getSubmissionType(), event.getSubmissionType())
                        || !Objects.equals(row.getServiceId(), event.getServiceId())
                        || !Objects.equals(
                            row.getNormalizedLeadPayload().path("phone_number").asText(),
                            event.getCallerNumber().trim())
                        || !Objects.equals(
                            row.getNormalizedLeadPayload().path("calledNumber").asText(),
                            event.getCalledNumber() == null ? "" : event.getCalledNumber())))
                  throw new ResponseStatusException(
                      HttpStatus.CONFLICT, "Call identity or classification changed");
                if (!Objects.equals(row.getRecordingId(), event.getRecordingId())) {
                  if (canFallbackToJson(row, event, recordingPolicy)) {
                    setSubmissionData(row, event);
                    row.setUpdatedAt(Instant.now());
                    return repository.saveAndFlush(row);
                  }
                  if (!isStaleRecordingEvent(row, event, recordingPolicy))
                    throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Call recording classification changed");
                }
                return row;
              }
              row = new CallLeadIngestLog();
              row.setCallUniqueId(event.getUniqueId());
              row.setCallLinkedId(event.getUniqueId());
              row.setIdempotencyKey(event.getUniqueId());
              setSubmissionData(row, event);
              return repository.saveAndFlush(row);
            });
      } catch (DataIntegrityViolationException ex) {
        if (attempt != 0 || !repository.existsByIdempotencyKey(event.getUniqueId())) throw ex;
        // Concurrent delivery inserted the same key. Re-enter a new transaction and lock that row.
      }
    }
  }

  private void setSubmissionData(CallLeadIngestLog row, CallEventRequest event) {
    row.setSchemaVersion(event.getSchemaVersion());
    row.setServiceId(event.getServiceId());
    row.setSubmissionType(event.getSubmissionType());
    row.setIvrLanguage(event.getIvrLanguage());
    row.setCallbackReason(event.getCallbackReason());
    row.setVoiceStatus(event.getVoiceStatus());
    row.setFinishReason(event.getFinishReason());
    row.setRecordingId(event.getRecordingId());
    row.setRawEventSnapshot(mapper.valueToTree(event));
    row.setNormalizedLeadPayload(payloads.create(event));
    row.setProcessingStatus(
        event.getRecordingId() != null
            ? CallLeadProcessingStatus.WAITING_FOR_RECORDING
            : CallLeadProcessingStatus.RECEIVED);
  }

  private static boolean canFallbackToJson(
      CallLeadIngestLog row, CallEventRequest event, RecordingPolicy policy) {
    // A hangup observed before recording finalization can be followed by a
    // capture failure. Only switch an unclaimed, unfinished optional recording.
    return policy == RecordingPolicy.OPTIONAL
        && row.getRecordingId() != null
        && event.getRecordingId() == null
        && "FAILED".equals(event.getCaptureStatus())
        && row.getProcessingStatus() == CallLeadProcessingStatus.WAITING_FOR_RECORDING
        && row.getRecordingSha256() == null
        && row.getClaimToken() == null
        && row.getNormalizedLeadPayload() != null
        && "RECORDING".equals(row.getNormalizedLeadPayload().path("captureStatus").asText());
  }

  private static boolean isStaleRecordingEvent(
      CallLeadIngestLog row, CallEventRequest event, RecordingPolicy policy) {
    return policy == RecordingPolicy.OPTIONAL
        && row.getRecordingId() == null
        && event.getRecordingId() != null
        && "RECORDING".equals(event.getCaptureStatus())
        && row.getNormalizedLeadPayload() != null
        && "FAILED".equals(row.getNormalizedLeadPayload().path("captureStatus").asText());
  }

  public DispatchClaim claim(UUID id, boolean multipart, String digest, JsonNode finalPayload) {
    return transactions.execute(
        tx -> {
          CallLeadIngestLog row = repository.lockById(id).orElseThrow();
          if (multipart && (row.getRecordingId() == null || digest == null))
            throw new ResponseStatusException(
                HttpStatus.CONFLICT, "Call has no registered recording");
          if (digest != null
              && row.getRecordingSha256() != null
              && finalPayload != null
              && !samePayload(finalPayload, row.getNormalizedLeadPayload()))
            throw new ResponseStatusException(
                HttpStatus.CONFLICT, "Recording metadata changed for an existing id");
          if (row.getProcessingStatus() == CallLeadProcessingStatus.SENT) {
            if (multipart && !digest.equals(row.getRecordingSha256()))
              throw new ResponseStatusException(
                  HttpStatus.CONFLICT, "Recording bytes changed for an existing id");
            return new DispatchClaim(
                row.getId(), null, row.getNormalizedLeadPayload(), row.getIdempotencyKey(), true);
          }
          if (row.getClaimExpiresAt() != null && row.getClaimExpiresAt().isAfter(Instant.now()))
            return null;
          if (!multipart
              && row.getNextRetryAt() != null
              && row.getNextRetryAt().isAfter(Instant.now())) return null;
          if (!multipart
              && (row.getProcessingStatus() == CallLeadProcessingStatus.WAITING_FOR_RECORDING
                  || row.getRecordingId() != null
                  || row.getProcessingStatus() == CallLeadProcessingStatus.FAILED_PERMANENT
                  || row.getProcessingStatus() == CallLeadProcessingStatus.SKIPPED_NO_REGISTRY_URL))
            return null;
          if (digest != null
              && row.getRecordingSha256() != null
              && !digest.equals(row.getRecordingSha256()))
            throw new ResponseStatusException(
                HttpStatus.CONFLICT, "Recording bytes changed for an existing id");
          UUID token = UUID.randomUUID();
          row.setClaimToken(token);
          row.setClaimExpiresAt(Instant.now().plusSeconds(120));
          row.setProcessingStatus(CallLeadProcessingStatus.SENDING);
          row.setUpdatedAt(Instant.now());
          if (digest != null) row.setRecordingSha256(digest);
          if (finalPayload != null) {
            row.setNormalizedLeadPayload(finalPayload);
            row.setVoiceStatus(finalPayload.path("voiceStatus").asText(null));
            row.setFinishReason(finalPayload.path("finishReason").asText(null));
            row.setIvrLanguage(finalPayload.path("ivrLanguage").asText(null));
          }
          repository.saveAndFlush(row);
          return new DispatchClaim(
              row.getId(),
              token,
              row.getNormalizedLeadPayload().deepCopy(),
              row.getIdempotencyKey(),
              false);
        });
  }

  public void complete(DispatchClaim claim, String response) {
    transactions.executeWithoutResult(
        tx -> {
          CallLeadIngestLog row = repository.lockById(claim.id()).orElseThrow();
          if (!Objects.equals(row.getClaimToken(), claim.token()))
            throw new IllegalStateException("Dispatch lease expired");
          row.setProcessingStatus(CallLeadProcessingStatus.SENT);
          row.setSentAt(Instant.now());
          row.setUpdatedAt(Instant.now());
          row.setExternalResponseSnippet(
              response == null ? "" : response.substring(0, Math.min(2048, response.length())));
          row.setLastError(null);
          row.setNextRetryAt(null);
          row.setClaimToken(null);
          row.setClaimExpiresAt(null);
          repository.saveAndFlush(row);
        });
  }

  public boolean renew(DispatchClaim claim) {
    return Boolean.TRUE.equals(
        transactions.execute(
            tx -> {
              CallLeadIngestLog row = repository.lockById(claim.id()).orElseThrow();
              if (!Objects.equals(row.getClaimToken(), claim.token())) return false;
              row.setClaimExpiresAt(Instant.now().plusSeconds(120));
              repository.saveAndFlush(row);
              return true;
            }));
  }

  public void fail(DispatchClaim claim, String message, boolean multipart) {
    transactions.executeWithoutResult(
        tx -> {
          CallLeadIngestLog row = repository.lockById(claim.id()).orElseThrow();
          if (!Objects.equals(row.getClaimToken(), claim.token())) return;
          int attempts = row.getAttemptCount() + 1;
          row.setAttemptCount(attempts);
          row.setProcessingStatus(
              multipart
                  ? CallLeadProcessingStatus.WAITING_FOR_RECORDING
                  : attempts < 5
                      ? CallLeadProcessingStatus.FAILED_RETRYABLE
                      : CallLeadProcessingStatus.FAILED_PERMANENT);
          row.setNextRetryAt(
              multipart || attempts >= 5
                  ? null
                  : Instant.now().plusSeconds(60L * (1L << attempts)));
          row.setLastError(
              message == null ? null : message.substring(0, Math.min(4000, message.length())));
          row.setUpdatedAt(Instant.now());
          row.setClaimToken(null);
          row.setClaimExpiresAt(null);
          repository.saveAndFlush(row);
        });
  }

  public void noDestination(DispatchClaim claim) {
    transactions.executeWithoutResult(
        tx -> {
          CallLeadIngestLog row = repository.lockById(claim.id()).orElseThrow();
          if (!Objects.equals(row.getClaimToken(), claim.token())) return;
          row.setProcessingStatus(CallLeadProcessingStatus.SKIPPED_NO_REGISTRY_URL);
          row.setUpdatedAt(Instant.now());
          row.setClaimToken(null);
          row.setClaimExpiresAt(null);
          repository.saveAndFlush(row);
        });
  }

  public record DispatchClaim(
      UUID id, UUID token, JsonNode payload, String leadId, boolean alreadySent) {}

  private static boolean samePayload(JsonNode left, JsonNode right) {
    // PostgreSQL jsonb can return a small Java long as an integer node. Numeric
    // representation changes are not changes to the recording metadata.
    return left.equals(
        (a, b) ->
            a.isNumber() && b.isNumber()
                ? a.decimalValue().compareTo(b.decimalValue())
                : a.equals(b) ? 0 : 1,
        right);
  }
}
