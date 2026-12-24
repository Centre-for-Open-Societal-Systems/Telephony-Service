package com.registry.telephony.handlers;

import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.config.TelephonyProperties;
import com.registry.telephony.job.LeadDispatchService;
import com.registry.telephony.persistence.CallLeadIngestLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class SubmissionIntakeService {
  private final SubmissionClassifier classifier;
  private final SubmissionStore store;
  private final TelephonyProperties properties;
  private final LeadDispatchService dispatcher;

  public CallLeadIngestLog receive(CallEventRequest event, boolean recordingUpload) {
    classifier.normalize(event);
    if (!classifier.validCaller(event.getCallerNumber())) {
      log.info("Submission skipped callId={} reason=INVALID_CALLER", event.getUniqueId());
      return null;
    }
    if (classifier.unavailableCapture(event)) {
      log.info("Submission skipped callId={} reason=CAPTURE_{}", event.getUniqueId(), event.getCaptureStatus());
      return null;
    }
    boolean contextAllowed =
        properties.getLeadContextAllowlist().stream()
            .anyMatch(c -> c != null && c.trim().equals(event.getContext()));
    if (!contextAllowed) {
      log.info("Submission skipped callId={} reason=CONTEXT_NOT_ALLOWED", event.getUniqueId());
      return null;
    }
    CallLeadIngestLog row = store.register(event, classifier.recordingPolicy(event));
    log.info(
        "Submission registered callId={} submissionId={} serviceId={} submissionType={} status={} recordingUpload={}",
        event.getUniqueId(), row.getId(), row.getServiceId(), row.getSubmissionType(),
        row.getProcessingStatus(), recordingUpload);
    if (!recordingUpload && row.getRecordingId() == null) {
      log.info("Lead dispatch queued callId={} submissionId={}", event.getUniqueId(), row.getId());
      dispatcher.dispatchAsync(row.getId());
    }
    return row;
  }
}
