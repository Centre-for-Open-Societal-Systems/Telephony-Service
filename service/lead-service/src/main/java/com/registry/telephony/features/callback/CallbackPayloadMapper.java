package com.registry.telephony.features.callback;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.ServicePayloadMapper;
import org.springframework.stereotype.Component;

@Component
public class CallbackPayloadMapper implements ServicePayloadMapper {
  public String serviceId() {
    return null;
  }

  public void normalize(CallEventRequest event) {
    if (event.getCallbackReason() == null) event.setCallbackReason("EARLY_HANGUP");
    if (!java.util.Set.of("MENU_TIMEOUT", "EARLY_HANGUP", "INVALID_MENU_SELECTION")
        .contains(event.getCallbackReason()))
      throw new IllegalArgumentException("Unknown callbackReason");
  }

  public String submissionType() {
    return "CALLBACK_REQUEST";
  }

  public void contribute(CallEventRequest event, ObjectNode payload) {
    payload.put("leadSource", "IVR-Callback");
    payload.put("callStatus", "CALLBACK_REQUEST");
    payload.put("callbackReason", event.getCallbackReason());
  }
}
