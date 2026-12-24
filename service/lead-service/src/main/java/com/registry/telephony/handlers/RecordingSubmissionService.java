package com.registry.telephony.handlers;

import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.RecordingDelivery;
import com.registry.telephony.features.ServicePayloadMapper.RecordingPolicy;
import com.registry.telephony.job.DispatchLeaseService;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
@Slf4j
public class RecordingSubmissionService {
  private final SubmissionClassifier classifier;
  private final CallAuditService audit;
  private final SubmissionIntakeService intake;
  private final SubmissionPayloadFactory payloads;
  private final SubmissionStore store;
  private final Map<String, RecordingDelivery> deliveries;
  private final WavRecordingValidator wav;
  private final DispatchLeaseService leases;

  public RecordingSubmissionService(
      SubmissionClassifier classifier,
      CallAuditService audit,
      SubmissionIntakeService intake,
      SubmissionPayloadFactory payloads,
      SubmissionStore store,
      List<RecordingDelivery> deliveries,
      WavRecordingValidator wav,
      DispatchLeaseService leases) {
    this.classifier = classifier;
    this.audit = audit;
    this.intake = intake;
    this.payloads = payloads;
    this.store = store;
    this.deliveries = deliveries.stream()
        .collect(Collectors.toUnmodifiableMap(RecordingDelivery::serviceId, Function.identity()));
    this.wav = wav;
    this.leases = leases;
  }

  public Map<String, String> submit(
      UUID recordingId, CallEventRequest metadata, MultipartFile audio) {
    log.info("Recording upload received recordingId={} bytes={}", recordingId, audio.getSize());
    classifier.normalize(metadata);
    if (!Integer.valueOf(2).equals(metadata.getSchemaVersion())
        || !recordingId.toString().equals(metadata.getUniqueId())
        || !recordingId.toString().equals(metadata.getRecordingId()))
      throw new IllegalArgumentException("Recording and call IDs must match");
    String serviceId = metadata.getServiceId();
    RecordingDelivery delivery = serviceId == null ? null : deliveries.get(serviceId);
    if (delivery == null)
      throw new IllegalArgumentException("Service does not support recording delivery");
    if (classifier.recordingPolicy(metadata) == RecordingPolicy.OPTIONAL
        && !"COMPLETE".equals(metadata.getCaptureStatus()))
      throw new IllegalArgumentException("Optional recording must be finalized before delivery");
    if (metadata.getVoiceStatus() == null || metadata.getFinishReason() == null)
      throw new IllegalArgumentException("Recording voiceStatus and finishReason are required");
    delivery.validateSize(audio.getSize());
    String digest;
    try {
      digest = wav.validate(audio, metadata.getRecording());
    } catch (IOException ex) {
      throw new IllegalArgumentException("Unable to read recording");
    }
    log.info("Recording validated callId={} recordingId={} bytes={} voiceStatus={} finishReason={}",
        metadata.getUniqueId(), recordingId, audio.getSize(), metadata.getVoiceStatus(), metadata.getFinishReason());
    metadata.setEventType("RECORDING_READY");
    audit.save(metadata);
    var row = intake.receive(metadata, true);
    if (row == null)
      throw new ResponseStatusException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "Recording retained for review: caller, context or capture is not actionable");
    if (!delivery.configured()) {
      log.warn("Recording dispatch unavailable serviceId={} callId={} recordingId={} reason=DESTINATION_NOT_CONFIGURED",
          serviceId, metadata.getUniqueId(), recordingId);
      throw new ResponseStatusException(
          HttpStatus.SERVICE_UNAVAILABLE, "Recording endpoint is not configured");
    }
    var payload = payloads.create(metadata);
    var prepared = delivery.prepare(payload);
    var claim = store.claim(row.getId(), true, digest, payload);
    if (claim == null)
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, "Recording delivery is already in progress; retry later");
    if (claim.alreadySent()) {
      log.info("Recording already delivered serviceId={} callId={} recordingId={} submissionId={}",
          serviceId, claim.leadId(), recordingId, claim.id());
      return Map.of("status", "already_submitted", "recordingId", recordingId.toString());
    }
    try (var ignored = leases.maintain(claim)) {
      log.info("Sending recording serviceId={} callId={} recordingId={} submissionId={} bytes={}",
          serviceId, claim.leadId(), recordingId, claim.id(), audio.getSize());
      String response = prepared.post(audio, claim.leadId());
      // If this commit fails, the request must not acknowledge delivery. The source keeps its file.
      store.complete(claim, response);
      log.info("Recording delivery committed serviceId={} callId={} recordingId={} submissionId={} status=SENT",
          serviceId, claim.leadId(), recordingId, claim.id());
    } catch (Exception ex) {
      store.fail(claim, ex.getMessage(), true);
      Integer status = ex instanceof RestClientResponseException responseError
          ? responseError.getStatusCode().value() : null;
      log.warn("Recording delivery failed serviceId={} callId={} recordingId={} submissionId={} httpStatus={} errorType={}",
          serviceId, claim.leadId(), recordingId, claim.id(), status, ex.getClass().getSimpleName());
      throw new ResponseStatusException(
          HttpStatus.BAD_GATEWAY, "Central recording delivery was not durably acknowledged", ex);
    }
    return Map.of("status", "submitted", "recordingId", recordingId.toString());
  }
}
