package com.telephony.event.server;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CallEventMapperTest {
    private final CallEventMapper mapper = new CallEventMapper(new ObjectMapper(), "public, campaign");

    private Map<String, String> headers() {
        Map<String, String> h = new HashMap<>();
        h.put("Event-Name", "CHANNEL_HANGUP_COMPLETE");
        h.put("Call-Direction", "inbound");
        h.put("Caller-Context", "public");
        h.put("Unique-ID", "call-123");
        h.put("Event-Date-Timestamp", "1700000000123456");
        h.put("Caller-Destination-Number", "ivr_grievance_finish");
        h.put("variable_lead_did", "+251700000000");
        h.put("Caller-Caller-ID-Number", "+251911111111");
        return h;
    }

    @Test
    void mapsServiceAndRecordingContractWhilePreservingOriginalHeadersAndDid() {
        Map<String, String> h = headers();
        h.put("variable_service_id", "future-custom-service");
        h.put("variable_submission_type", "RECORDED_GRIEVANCE");
        h.put("variable_ivr_lang", "AM");
        h.put("variable_recording_id", "call-123");
        h.put("variable_voice_status", "SPEECH_DETECTED");
        h.put("variable_capture_status", "COMPLETE");
        h.put("variable_finish_reason", "HANGUP");
        h.put("variable_service_data", "{\"category\":\"water\",\"custom\":42}");
        h.put("variable_duration", "350");
        Map<String, Object> event = mapper.map(h);
        assertEquals(2, event.get("schemaVersion"));
        assertEquals("CALL_HANGUP", event.get("eventType"));
        assertEquals("future-custom-service", event.get("serviceId"));
        assertEquals("AM", event.get("ivrLanguage"));
        assertEquals("COMPLETE", event.get("captureStatus"));
        assertEquals("call-123", event.get("recordingId"));
        assertEquals("+251700000000", event.get("calledNumber"));
        assertEquals("2023-11-14T22:13:20.123456Z", event.get("timestamp"));
        assertEquals(42, ((com.fasterxml.jackson.databind.JsonNode)event.get("serviceData")).get("custom").asInt());
        assertEquals(h, event.get("rawHeaders"));
    }

    @Test
    void earlyHangupIsNewSchemaWithNoInventedServiceOrRecording() {
        Map<String, Object> event = mapper.map(headers());
        assertEquals(2, event.get("schemaVersion"));
        assertNull(event.get("serviceId"));
        assertNull(event.get("recordingId"));
        assertNull(event.get("submissionType"));
    }

    @Test
    void excludesOtherDirectionsAndContextsAndNonCallEvents() {
        Map<String, String> h = headers();
        h.put("Call-Direction", "outbound"); assertNull(mapper.map(h));
        h.put("Call-Direction", "inbound"); h.put("Caller-Context", "private"); assertNull(mapper.map(h));
        h.put("Caller-Context", "public"); h.put("Event-Name", "HEARTBEAT"); assertNull(mapper.map(h));
        h.put("Event-Name", "CHANNEL_ANSWER"); h.remove("Unique-ID"); assertNull(mapper.map(h));
    }

    @Test
    void usesRealCallerFallbackAndRetainsMalformedServiceDataForAudit() {
        Map<String, String> h = headers();
        h.put("variable_origination_caller_id_number", "public");
        h.put("Channel-Caller-ID-Number", " ");
        h.put("variable_service_data", "not-json");
        h.put("Event-Date-Timestamp", "bad");
        Instant before = Instant.now();
        Map<String, Object> event = mapper.map(h);
        assertEquals("+251911111111", event.get("callerNumber"));
        assertTrue(((com.fasterxml.jackson.databind.JsonNode)event.get("serviceData")).isEmpty());
        assertEquals("not-json", ((Map<?, ?>)event.get("rawHeaders")).get("variable_service_data"));
        assertFalse(Instant.parse((String)event.get("timestamp")).isBefore(before));
    }

    @Test
    void onlyExplicitLegacyMarkerSelectsVersionOne() {
        Map<String, String> h = headers();
        h.put("variable_telephony_schema_version", "1");
        assertEquals(1, mapper.map(h).get("schemaVersion"));
    }
}
