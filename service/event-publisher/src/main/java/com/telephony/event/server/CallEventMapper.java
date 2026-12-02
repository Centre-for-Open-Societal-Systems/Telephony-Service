package com.telephony.event.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Translates caller-facing ESL channel events without assigning a business service. */
@Component
@Slf4j
public class CallEventMapper {
    private final ObjectMapper mapper;
    private final Set<String> contexts;

    public CallEventMapper(ObjectMapper mapper,
            @Value("${telephony.esl.context-allowlist:public}") String contexts) {
        this.mapper = mapper;
        this.contexts = Arrays.stream(contexts.split(",")).map(String::trim)
                .filter(s -> !s.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    public Map<String, Object> map(Map<String, String> headers) {
        String type = switch (headers.getOrDefault("Event-Name", "")) {
            case "CHANNEL_CREATE" -> "CALL_START";
            case "CHANNEL_ANSWER" -> "CALL_ANSWER";
            case "CHANNEL_HANGUP_COMPLETE" -> "CALL_HANGUP";
            default -> null;
        };
        String context = headers.get("Caller-Context");
        if (type == null || !"inbound".equalsIgnoreCase(headers.get("Call-Direction"))
                || context == null || !contexts.contains(context)) {
            return null;
        }
        String callId = value(headers.get("Unique-ID"));
        if (callId == null) {
            log.warn("Ignoring channel event without Unique-ID");
            return null;
        }

        Map<String, Object> event = new LinkedHashMap<>();
        // A new publisher always identifies the new contract, including early hangups
        // before the dialplan has set variables. Only explicit version 1 enables legacy mode.
        event.put("schemaVersion", "1".equals(headers.get("variable_telephony_schema_version")) ? 1 : 2);
        event.put("eventType", type);
        event.put("uniqueId", callId);
        event.put("callerNumber", firstCaller(headers));
        event.put("calledNumber", first(headers.get("variable_lead_did"), headers.get("Caller-Destination-Number")));
        event.put("context", headers.get("Caller-Context"));
        event.put("timestamp", eventTime(headers.get("Event-Date-Timestamp")).toString());
        event.put("serviceId", value(headers.get("variable_service_id")));
        event.put("submissionType", value(headers.get("variable_submission_type")));
        event.put("ivrLanguage", value(headers.get("variable_ivr_lang")));
        event.put("ivrSelection", value(headers.get("variable_ivr_selection")));
        event.put("ivrResult", value(headers.get("variable_ivr_result")));
        event.put("callbackReason", value(headers.get("variable_callback_reason")));
        event.put("voiceStatus", value(headers.get("variable_voice_status")));
        event.put("captureStatus", value(headers.get("variable_capture_status")));
        event.put("captureError", value(headers.get("variable_capture_error")));
        event.put("finishReason", value(headers.get("variable_finish_reason")));
        event.put("recordingId", value(headers.get("variable_recording_id")));
        event.put("serviceData", serviceData(headers.get("variable_service_data"), callId));
        event.put("rawHeaders", new LinkedHashMap<>(headers));
        return event;
    }

    private JsonNode serviceData(String json, String callId) {
        if (json == null || json.isBlank()) return mapper.createObjectNode();
        try {
            JsonNode parsed = mapper.readTree(json);
            if (parsed != null && parsed.isObject()) return parsed;
        } catch (Exception ignored) {
            // Raw headers retain the original value for investigation and replay.
        }
        log.warn("Invalid service_data JSON for call {}; retaining raw headers", callId);
        return mapper.createObjectNode();
    }

    private static Instant eventTime(String timestamp) {
        try {
            long micros = Long.parseLong(timestamp);
            if (micros > 0) return Instant.ofEpochSecond(micros / 1_000_000, (micros % 1_000_000) * 1_000);
        } catch (Exception ignored) { }
        return Instant.now();
    }

    private static String firstCaller(Map<String, String> headers) {
        for (String key : new String[]{"variable_origination_caller_id_number", "Channel-Caller-ID-Number", "Caller-Caller-ID-Number"}) {
            String caller = value(headers.get(key));
            if (caller != null && !"public".equalsIgnoreCase(caller)) return caller;
        }
        return null;
    }

    private static String first(String... values) {
        for (String item : values) if (value(item) != null) return value(item);
        return null;
    }

    private static String value(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
