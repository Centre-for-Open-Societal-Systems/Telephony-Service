package com.registry.telephony.features;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.registry.telephony.api.CallEventRequest;

/** Copy this small interface and a feature mapper when adding a business service. */
public interface ServicePayloadMapper {
  /** Stable business identifier; null identifies the shared callback feature. */
  String serviceId();

  String submissionType();

  enum RecordingPolicy {
    NONE,
    OPTIONAL,
    REQUIRED
  }

  default RecordingPolicy recordingPolicy() {
    return RecordingPolicy.NONE;
  }

  default void normalize(CallEventRequest event) {}

  void contribute(CallEventRequest event, ObjectNode payload);
}
