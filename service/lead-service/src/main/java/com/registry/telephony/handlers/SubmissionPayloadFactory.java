package com.registry.telephony.handlers;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.ServicePayloadMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class SubmissionPayloadFactory {
  private final ObjectMapper mapper;
  private final Map<String, ServicePayloadMapper> features;

  public SubmissionPayloadFactory(ObjectMapper mapper, List<ServicePayloadMapper> features) {
    this.mapper = mapper;
    this.features =
        features.stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    ServicePayloadMapper::submissionType, Function.identity()));
  }

  public ObjectNode create(CallEventRequest event) {
    ObjectNode payload = mapper.createObjectNode();
    payload.put("leadId", event.getUniqueId());
    payload.put("phone_number", event.getCallerNumber().trim());
    payload.put("location", "Unknown");
    payload.put("callerNumber", event.getCallerNumber().trim());
    payload.put("calledNumber", event.getCalledNumber() == null ? "" : event.getCalledNumber());
    payload.put(
        "callStartTime",
        event.getTimestamp() == null ? Instant.now().toString() : event.getTimestamp());
    payload.put("callDurationSeconds", duration(event));
    if (event.getSchemaVersion() == null || event.getSchemaVersion() == 1) {
      payload.put("callStatus", "MISSED");
      payload.put("leadSource", "MissedCall-Campaign");
      return payload;
    }
    payload.put("schemaVersion", 2);
    payload.put("callId", event.getUniqueId());
    payload.put("serviceId", event.getServiceId());
    payload.put("submissionType", event.getSubmissionType());
    payload.put("ivrLanguage", event.getIvrLanguage());
    if (event.getCaptureStatus() != null) payload.put("captureStatus", event.getCaptureStatus());
    payload.set(
        "serviceData",
        event.getServiceData() == null
            ? mapper.createObjectNode()
            : event.getServiceData().deepCopy());
    if (event.getRecording() != null)
      payload.set("recording", mapper.valueToTree(event.getRecording()));
    ServicePayloadMapper feature = features.get(event.getSubmissionType());
    if (feature == null)
      throw new IllegalArgumentException("No payload mapper registered for submissionType");
    feature.contribute(event, payload);
    return payload;
  }

  private static int duration(CallEventRequest e) {
    if (e.getRawHeaders() == null) return 0;
    for (String key : List.of("variable_billsec", "variable_duration")) {
      try {
        int value = Integer.parseInt(e.getRawHeaders().getOrDefault(key, "0"));
        if (value > 0) return value;
      } catch (NumberFormatException ignored) {
      }
    }
    return 0;
  }
}
