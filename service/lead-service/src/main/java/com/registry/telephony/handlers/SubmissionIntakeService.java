package com.registry.telephony.handlers;

import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.config.TelephonyProperties;
import com.registry.telephony.job.LeadDispatchService;
import com.registry.telephony.persistence.CallLeadIngestLog;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SubmissionIntakeService {
  private final SubmissionClassifier classifier;
  private final SubmissionStore store;
  private final TelephonyProperties properties;
  private final LeadDispatchService dispatcher;

  public CallLeadIngestLog receive(CallEventRequest event, boolean recordingUpload) {
    classifier.normalize(event);
    if (!classifier.validCaller(event.getCallerNumber()) || classifier.unavailableCapture(event))
      return null;
    boolean contextAllowed =
        properties.getLeadContextAllowlist().stream()
            .anyMatch(c -> c != null && c.trim().equals(event.getContext()));
    if (!contextAllowed) return null;
    CallLeadIngestLog row = store.register(event);
    if (!recordingUpload && !classifier.requiresRecording(event))
      dispatcher.dispatchAsync(row.getId());
    return row;
  }
}
