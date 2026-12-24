package com.registry.telephony.features.credit;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.RecordingFields;
import com.registry.telephony.features.ServicePayloadMapper;
import org.springframework.stereotype.Component;

@Component
public class CreditPayloadMapper implements ServicePayloadMapper {
  public static final String SERVICE_ID = "access-to-credit";

  public String serviceId() {
    return SERVICE_ID;
  }

  public RecordingPolicy recordingPolicy() {
    return RecordingPolicy.OPTIONAL;
  }

  public void normalize(CallEventRequest event) {
    event.setCallbackReason(null);
    String status = event.getCaptureStatus();
    if ("COMPLETE".equals(status) || "RECORDING".equals(status)) {
      RecordingFields.normalize(event);
    } else if ("FAILED".equals(status)) {
      // An unsuccessful capture still produces a credit request. Preserve the
      // capture status/error for the audit and use the JSON delivery path.
      if (event.getRecordingId() != null) RecordingFields.normalize(event);
      event.setRecordingId(null);
      event.setRecording(null);
    } else if (event.getRecordingId() != null || event.getRecording() != null) {
      throw new IllegalArgumentException("Credit recording requires an explicit capture status");
    }
  }

  public String submissionType() {
    return "CREDIT_REQUEST";
  }

  public void contribute(CallEventRequest event, ObjectNode payload) {
    payload.put("leadSource", "Credit-IVR");
    payload.put("callStatus", "CREDIT_REQUEST");
    if (event.getRecordingId() != null) RecordingFields.contribute(event, payload);
    if ("FAILED".equals(event.getCaptureStatus()) && event.getCaptureError() != null)
      payload.put("captureError", event.getCaptureError());
  }
}
