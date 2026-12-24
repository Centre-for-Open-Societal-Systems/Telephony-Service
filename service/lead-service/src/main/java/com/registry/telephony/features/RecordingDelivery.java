package com.registry.telephony.features;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.multipart.MultipartFile;

/** A service's outbound recording contract with the central Leads API. */
public interface RecordingDelivery {
  String serviceId();

  boolean configured();

  void validateSize(long size);

  /** Validates business metadata and prepares the request before a delivery claim is acquired. */
  PreparedRecording prepare(JsonNode payload);

  @FunctionalInterface
  interface PreparedRecording {
    /** Returns the central response after verifying that it acknowledges stored audio. */
    String post(MultipartFile recording, String leadId);
  }
}
