package com.registry.telephony.features;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.handlers.SubmissionClassifier;
import java.util.Set;

/** Common identity and capture fields for services accepting caller recordings. */
public final class RecordingFields {
  private RecordingFields() {}

  public static void normalize(CallEventRequest event) {
    if (event.getRecordingId() == null) event.setRecordingId(event.getUniqueId());
    event.setRecordingId(
        SubmissionClassifier.canonicalUuid(event.getRecordingId(), "recordingId"));
    if (!event.getUniqueId().equals(event.getRecordingId()))
      throw new IllegalArgumentException("recordingId must match uniqueId");
    if (event.getVoiceStatus() != null
        && !Set.of("SPEECH_DETECTED", "NO_SPEECH").contains(event.getVoiceStatus()))
      throw new IllegalArgumentException("Unknown voiceStatus");
    if (event.getFinishReason() != null
        && !Set.of("DTMF", "HANGUP", "SILENCE_TIMEOUT").contains(event.getFinishReason()))
      throw new IllegalArgumentException("Unknown finishReason");
  }

  public static void contribute(CallEventRequest event, ObjectNode payload) {
    payload.put("recordingId", event.getRecordingId());
    if (event.getVoiceStatus() != null) payload.put("voiceStatus", event.getVoiceStatus());
    if (event.getFinishReason() != null) payload.put("finishReason", event.getFinishReason());
  }
}
