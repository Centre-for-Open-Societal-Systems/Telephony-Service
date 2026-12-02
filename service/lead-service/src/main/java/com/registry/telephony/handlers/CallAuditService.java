package com.registry.telephony.handlers;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.persistence.CallEventLog;
import com.registry.telephony.persistence.CallEventLogRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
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
    boolean captureFailed = classifier.unavailableCapture(event);
    row.setActionable(validCaller && !captureFailed);
    row.setAuditFlag(
        !validCaller
            ? "INVALID_CALLER"
            : captureFailed ? "CAPTURE_" + event.getCaptureStatus() : null);
    row.setRawHeaders(mapper.valueToTree(event.getRawHeaders()));
    row.setEventPayload(mapper.valueToTree(event));
    return repository.saveAndFlush(row);
  }
}
