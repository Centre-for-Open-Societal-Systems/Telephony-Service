package com.registry.telephony.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import lombok.Data;

/**
 * DTO for call events received from event-publisher via REST. Matches the payload structure sent by
 * EslOutboundServer.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class CallEventRequest {

  private Integer schemaVersion;
  private String eventType;
  private String uniqueId;
  private String callerNumber;
  private String calledNumber;
  private String context;
  private String timestamp;
  private String serviceId;
  private String submissionType;
  private String ivrLanguage;
  private String callbackReason;
  private String voiceStatus;
  private String finishReason;
  private String recordingId;
  private String captureStatus;
  private String captureError;
  private JsonNode serviceData;
  private RecordingMetadata recording;
  private Map<String, String> rawHeaders;

  @Data
  @JsonIgnoreProperties(ignoreUnknown = true)
  public static class RecordingMetadata {
    private String contentType;
    private Double durationSeconds;
    private Long sizeBytes;
  }
}
