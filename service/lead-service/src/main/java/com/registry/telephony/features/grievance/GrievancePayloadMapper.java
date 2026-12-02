package com.registry.telephony.features.grievance;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.ServicePayloadMapper;
import org.springframework.stereotype.Component;

@Component
public class GrievancePayloadMapper implements ServicePayloadMapper {
  public static final String SERVICE_ID = "access-to-grievance";

  public String serviceId() {
    return SERVICE_ID;
  }

  public boolean requiresRecording() {
    return true;
  }

  public void normalize(CallEventRequest event) {
    event.setCallbackReason(null);
    if (event.getRecordingId() == null) event.setRecordingId(event.getUniqueId());
    event.setRecordingId(
        com.registry.telephony.handlers.SubmissionClassifier.canonicalUuid(
            event.getRecordingId(), "recordingId"));
    if (!event.getUniqueId().equals(event.getRecordingId()))
      throw new IllegalArgumentException("recordingId must match uniqueId");
    if (event.getVoiceStatus() != null
        && !java.util.Set.of("SPEECH_DETECTED", "NO_SPEECH").contains(event.getVoiceStatus()))
      throw new IllegalArgumentException("Unknown voiceStatus");
    if (event.getFinishReason() != null
        && !java.util.Set.of("DTMF", "HANGUP", "SILENCE_TIMEOUT").contains(event.getFinishReason()))
      throw new IllegalArgumentException("Unknown finishReason");
  }

  public String submissionType() {
    return "RECORDED_GRIEVANCE";
  }

  public void contribute(CallEventRequest event, ObjectNode payload) {
    payload.put("leadSource", "Grievance-IVR");
    payload.put("callStatus", "RECORDED_GRIEVANCE");
    payload.put("recordingId", event.getRecordingId());
    if (event.getVoiceStatus() != null) payload.put("voiceStatus", event.getVoiceStatus());
    if (event.getFinishReason() != null) payload.put("finishReason", event.getFinishReason());
  }
}
