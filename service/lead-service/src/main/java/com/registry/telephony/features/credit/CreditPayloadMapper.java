package com.registry.telephony.features.credit;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.ServicePayloadMapper;
import org.springframework.stereotype.Component;

@Component
public class CreditPayloadMapper implements ServicePayloadMapper {
  public String serviceId() {
    return "access-to-credit";
  }

  public void normalize(CallEventRequest event) {
    event.setCallbackReason(null);
  }

  public String submissionType() {
    return "CREDIT_REQUEST";
  }

  public void contribute(CallEventRequest event, ObjectNode payload) {
    payload.put("leadSource", "Credit-IVR");
    payload.put("callStatus", "CREDIT_REQUEST");
  }
}
