package com.registry.telephony.handlers;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.ServicePayloadMapper.RecordingPolicy;
import com.registry.telephony.persistence.CallEventLog;
import com.registry.telephony.persistence.CallEventLogRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class CallAuditService {
  private final CallEventLogRepository repository;
  private final ObjectMapper mapper;
  private final SubmissionClassifier classifier;

  public CallEventLog save(CallEventRequest event) {
    CallEventLog row = new CallEventLog();
    row.setEventType(event.getEventType());
    row.setCallUniqueId(event.getUniqueId());
    row.setCallerNumber(event.getCallerNumber());
    row.setCalledNumber(event.getCalledNumber());
    row.setContext(event.getContext());
    row.setEventTimestamp(event.getTimestamp());
    row.setServiceId(event.getServiceId());
    row.setSubmissionType(event.getSubmissionType());
    row.setIvrLanguage(event.getIvrLanguage());
    boolean validCaller = classifier.validCaller(event.getCallerNumber());
    boolean unavailable = classifier.unavailableCapture(event);
    boolean captureFailed = unavailable
        || (classifier.recordingPolicy(event) == RecordingPolicy.OPTIONAL
            && "FAILED".equals(event.getCaptureStatus()));
    row.setActionable(validCaller && !unavailable);
    row.setAuditFlag(
        !validCaller
            ? "INVALID_CALLER"
            : captureFailed ? "CAPTURE_" + event.getCaptureStatus() : null);
    row.setRawHeaders(mapper.valueToTree(event.getRawHeaders()));
    row.setEventPayload(mapper.valueToTree(event));
    CallEventLog saved = repository.saveAndFlush(row);
    log.info(
        "Call event saved callId={} eventId={} eventType={} serviceId={} submissionType={} "
            + "language={} actionable={} auditFlag={} captureStatus={} voiceStatus={} finishReason={}",
        saved.getCallUniqueId(), saved.getId(), saved.getEventType(), saved.getServiceId(),
        saved.getSubmissionType(), saved.getIvrLanguage(), saved.isActionable(), saved.getAuditFlag(),
        event.getCaptureStatus(), event.getVoiceStatus(), event.getFinishReason());
    return saved;
  }
}
