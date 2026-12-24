package com.registry.telephony.handlers;

import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.ServicePayloadMapper;
import com.registry.telephony.features.ServicePayloadMapper.RecordingPolicy;
import java.util.*;
import org.springframework.stereotype.Component;

/** Shared envelope validation. New feature beans own service-specific rules. */
@Component
public class SubmissionClassifier {
  private final Map<String, ServicePayloadMapper> features = new HashMap<>();

  public SubmissionClassifier(List<ServicePayloadMapper> mappers) {
    for (var mapper : mappers) {
      if (features.putIfAbsent(mapper.serviceId(), mapper) != null)
        throw new IllegalStateException("Duplicate serviceId");
    }
    if (!features.containsKey(null))
      throw new IllegalStateException("A callback feature is required");
  }

  public void normalize(CallEventRequest event) {
    if (event.getUniqueId() == null
        || event.getUniqueId().isBlank()
        || event.getUniqueId().length() > 64)
      throw new IllegalArgumentException("A call uniqueId is required");
    checkLength(event.getCallerNumber(), 32, "callerNumber");
    checkLength(event.getCalledNumber(), 32, "calledNumber");
    checkLength(event.getContext(), 64, "context");
    checkLength(event.getTimestamp(), 64, "timestamp");
    if (event.getSchemaVersion() == null || event.getSchemaVersion() == 1) {
      event.setServiceId("access-to-credit");
      event.setSubmissionType("CREDIT_REQUEST");
      return;
    }
    if (event.getSchemaVersion() != 2)
      throw new IllegalArgumentException("Unsupported schemaVersion");
    event.setUniqueId(canonicalUuid(event.getUniqueId(), "uniqueId"));
    if (event.getServiceId() != null && event.getServiceId().isBlank()) event.setServiceId(null);
    if (event.getIvrLanguage() != null && event.getIvrLanguage().isBlank())
      event.setIvrLanguage(null);
    if (event.getIvrLanguage() != null && !Set.of("EN", "AM").contains(event.getIvrLanguage()))
      throw new IllegalArgumentException("ivrLanguage must be EN, AM or null");
    if (event.getServiceData() != null && event.getServiceData().isNull())
      event.setServiceData(null);
    if (event.getServiceData() != null && !event.getServiceData().isObject())
      throw new IllegalArgumentException("serviceData must be a JSON object");
    if (event.getCaptureStatus() != null
        && !Set.of("NOT_STARTED", "RECORDING", "COMPLETE", "FAILED")
            .contains(event.getCaptureStatus()))
      throw new IllegalArgumentException("Unknown captureStatus");
    checkLength(event.getCaptureError(), 4000, "captureError");
    var feature = feature(event);
    if (feature.recordingPolicy() == RecordingPolicy.NONE
        && (event.getRecordingId() != null || event.getRecording() != null))
      throw new IllegalArgumentException("This service does not accept a recording");
    if (event.getSubmissionType() != null
        && !event.getSubmissionType().equals(feature.submissionType()))
      throw new IllegalArgumentException("submissionType does not match serviceId");
    event.setSubmissionType(feature.submissionType());
    feature.normalize(event);
  }

  public boolean requiresRecording(CallEventRequest event) {
    return recordingPolicy(event) == RecordingPolicy.REQUIRED;
  }

  public RecordingPolicy recordingPolicy(CallEventRequest event) {
    if (event.getSchemaVersion() == null || event.getSchemaVersion() == 1)
      return RecordingPolicy.NONE;
    return feature(event).recordingPolicy();
  }

  public boolean unavailableCapture(CallEventRequest event) {
    return requiresRecording(event)
        && Set.of("NOT_STARTED", "FAILED")
            .contains(event.getCaptureStatus() == null ? "" : event.getCaptureStatus());
  }

  private ServicePayloadMapper feature(CallEventRequest event) {
    ServicePayloadMapper mapper = features.get(event.getServiceId());
    if (mapper == null) throw new IllegalArgumentException("Unknown serviceId");
    return mapper;
  }

  public boolean validCaller(String number) {
    if (number == null) return false;
    String n = number.trim();
    return n.matches("\\+?[0-9]{6,15}") && n.chars().anyMatch(c -> c >= '1' && c <= '9');
  }

  public static String canonicalUuid(String value, String field) {
    try {
      UUID id = UUID.fromString(value);
      if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
      return id.toString();
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException(field + " must be a UUID");
    }
  }

  private static void checkLength(String value, int max, String name) {
    if (value != null && value.length() > max)
      throw new IllegalArgumentException(name + " is too long");
  }
}
