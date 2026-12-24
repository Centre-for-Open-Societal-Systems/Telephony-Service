package com.registry.telephony.features.grievance;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.RecordingFields;
import com.registry.telephony.features.ServicePayloadMapper;
import org.springframework.stereotype.Component;

@Component
public class GrievancePayloadMapper implements ServicePayloadMapper {
  public static final String SERVICE_ID = "access-to-grievance";

  public String serviceId() {
    return SERVICE_ID;
  }

  public RecordingPolicy recordingPolicy() {
    return RecordingPolicy.REQUIRED;
  }

  public void normalize(CallEventRequest event) {
    event.setCallbackReason(null);
    RecordingFields.normalize(event);
  }

  public String submissionType() {
    return "RECORDED_GRIEVANCE";
  }

  public void contribute(CallEventRequest event, ObjectNode payload) {
    payload.put("leadSource", "Grievance-IVR");
    payload.put("callStatus", "RECORDED_GRIEVANCE");
    RecordingFields.contribute(event, payload);
  }
}
