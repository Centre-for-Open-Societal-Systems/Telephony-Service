package com.registry.telephony.handlers;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.callback.CallbackPayloadMapper;
import com.registry.telephony.features.credit.CreditPayloadMapper;
import com.registry.telephony.features.grievance.GrievancePayloadMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SubmissionPayloadFactoryTest {
  private final ObjectMapper json = new ObjectMapper();
  private final SubmissionPayloadFactory factory =
      new SubmissionPayloadFactory(
          json,
          List.of(
              new CreditPayloadMapper(),
              new GrievancePayloadMapper(),
              new CallbackPayloadMapper()));

  @Test
  void legacyShapeDoesNotAddVersion2Fields() {
    var e = event(null);
    e.setSchemaVersion(null);
    new SubmissionClassifier(
            java.util.List.of(
                new com.registry.telephony.features.credit.CreditPayloadMapper(),
                new com.registry.telephony.features.grievance.GrievancePayloadMapper(),
                new com.registry.telephony.features.callback.CallbackPayloadMapper()))
        .normalize(e);
    var p = factory.create(e);
    assertEquals("MISSED", p.path("callStatus").asText());
    assertFalse(p.has("serviceId"));
    assertFalse(p.has("schemaVersion"));
  }

  @Test
  void featureDataCannotOverwriteSharedCallerAndServiceFields() {
    var e = event("access-to-grievance");
    e.setVoiceStatus("NO_SPEECH");
    e.setFinishReason("HANGUP");
    e.setServiceData(json.createObjectNode().put("phone_number", "forged"));
    new SubmissionClassifier(
            java.util.List.of(
                new com.registry.telephony.features.credit.CreditPayloadMapper(),
                new com.registry.telephony.features.grievance.GrievancePayloadMapper(),
                new com.registry.telephony.features.callback.CallbackPayloadMapper()))
        .normalize(e);
    var p = factory.create(e);
    assertEquals("+251911000111", p.path("phone_number").asText());
    assertEquals("NO_SPEECH", p.path("voiceStatus").asText());
    assertEquals("RECORDED_GRIEVANCE", p.path("submissionType").asText());
    assertEquals("forged", p.path("serviceData").path("phone_number").asText());
  }

  @Test
  void callbackHasNoInventedServiceOrAudio() {
    var e = event(null);
    e.setCallbackReason("MENU_TIMEOUT");
    new SubmissionClassifier(
            java.util.List.of(
                new com.registry.telephony.features.credit.CreditPayloadMapper(),
                new com.registry.telephony.features.grievance.GrievancePayloadMapper(),
                new com.registry.telephony.features.callback.CallbackPayloadMapper()))
        .normalize(e);
    var p = factory.create(e);
    assertTrue(p.path("serviceId").isNull());
    assertEquals("MENU_TIMEOUT", p.path("callbackReason").asText());
    assertFalse(p.has("recordingId"));
  }

  private CallEventRequest event(String service) {
    var e = new CallEventRequest();
    e.setSchemaVersion(2);
    e.setUniqueId(UUID.randomUUID().toString());
    e.setCallerNumber("+251911000111");
    e.setServiceId(service);
    return e;
  }
}
