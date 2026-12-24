package com.registry.telephony.handlers;

import static org.junit.jupiter.api.Assertions.*;

import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.ServicePayloadMapper.RecordingPolicy;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SubmissionClassifierTest {
  private final SubmissionClassifier classifier =
      new SubmissionClassifier(
          java.util.List.of(
              new com.registry.telephony.features.credit.CreditPayloadMapper(),
              new com.registry.telephony.features.grievance.GrievancePayloadMapper(),
              new com.registry.telephony.features.callback.CallbackPayloadMapper()));

  private CallEventRequest event(String service) {
    var e = new CallEventRequest();
    e.setSchemaVersion(2);
    e.setUniqueId(UUID.randomUUID().toString());
    e.setServiceId(service);
    return e;
  }

  @Test
  void noSelectionBecomesCallbackWithoutInventingCredit() {
    var e = event(null);
    classifier.normalize(e);
    assertNull(e.getServiceId());
    assertEquals("CALLBACK_REQUEST", e.getSubmissionType());
    assertEquals("EARLY_HANGUP", e.getCallbackReason());
  }

  @Test
  void creditSelectionStaysCreditOnEarlyHangup() {
    var e = event("access-to-credit");
    e.setCallbackReason("EARLY_HANGUP");
    classifier.normalize(e);
    assertEquals("CREDIT_REQUEST", e.getSubmissionType());
    assertNull(e.getCallbackReason());
    assertEquals(RecordingPolicy.OPTIONAL, classifier.recordingPolicy(e));
    assertNull(e.getRecordingId());
  }

  @Test
  void creditCompleteRecordingUsesTheCallIdEvenWithoutSpeech() {
    var e = event("access-to-credit");
    e.setCaptureStatus("COMPLETE");
    e.setVoiceStatus("NO_SPEECH");
    classifier.normalize(e);
    assertEquals("CREDIT_REQUEST", e.getSubmissionType());
    assertEquals(e.getUniqueId(), e.getRecordingId());
    assertFalse(classifier.unavailableCapture(e));
  }

  @Test
  void creditFailedCaptureKeepsTheRequestActionable() {
    var e = event("access-to-credit");
    e.setCaptureStatus("FAILED");
    e.setRecordingId(e.getUniqueId());
    classifier.normalize(e);
    assertNull(e.getRecordingId());
    assertFalse(classifier.unavailableCapture(e));
  }

  @Test
  void creditRejectsContradictoryRecordingIdentity() {
    var e = event("access-to-credit");
    e.setCaptureStatus("COMPLETE");
    e.setRecordingId(UUID.randomUUID().toString());
    assertThrows(IllegalArgumentException.class, () -> classifier.normalize(e));
    e.setRecordingId(e.getUniqueId());
    e.setCaptureStatus("NOT_STARTED");
    assertThrows(IllegalArgumentException.class, () -> classifier.normalize(e));
  }

  @Test
  void grievanceKeepsNoSpeechAndRecordingIdentity() {
    var e = event("access-to-grievance");
    e.setVoiceStatus("NO_SPEECH");
    classifier.normalize(e);
    assertEquals("RECORDED_GRIEVANCE", e.getSubmissionType());
    assertEquals(e.getUniqueId(), e.getRecordingId());
    assertEquals("NO_SPEECH", e.getVoiceStatus());
  }

  @Test
  void legacyEventKeepsCreditCompatibility() {
    var e = event(null);
    e.setSchemaVersion(null);
    e.setUniqueId("legacy-call");
    classifier.normalize(e);
    assertEquals("CREDIT_REQUEST", e.getSubmissionType());
    assertEquals("access-to-credit", e.getServiceId());
    assertEquals(RecordingPolicy.NONE, classifier.recordingPolicy(e));
  }

  @Test
  void rejectsUnknownOrContradictoryService() {
    assertThrows(IllegalArgumentException.class, () -> classifier.normalize(event("unknown")));
    var e = event("access-to-credit");
    e.setSubmissionType("RECORDED_GRIEVANCE");
    assertThrows(IllegalArgumentException.class, () -> classifier.normalize(e));
  }

  @Test
  void rejectsMaliciousOrMismatchedIdentifiers() {
    var e = event("access-to-grievance");
    e.setUniqueId("../../secret");
    assertThrows(IllegalArgumentException.class, () -> classifier.normalize(e));
    e.setUniqueId(UUID.randomUUID().toString());
    e.setRecordingId(UUID.randomUUID().toString());
    assertThrows(IllegalArgumentException.class, () -> classifier.normalize(e));
  }

  @Test
  void withheldAndInvalidNumbersAreNotActionable() {
    for (String number :
        new String[] {null, "", "anonymous", "withheld", "public", "0000000000", "+1"})
      assertFalse(classifier.validCaller(number));
    assertTrue(classifier.validCaller("+251911000111"));
    assertTrue(classifier.validCaller("0911000111"));
  }

  @Test
  void newFeatureBeanWorksWithoutEditingSharedClassificationOrPayloadCode() {
    var feature =
        new com.registry.telephony.features.ServicePayloadMapper() {
          public String serviceId() {
            return "test-service";
          }

          public String submissionType() {
            return "TEST_REQUEST";
          }

          public void contribute(
              CallEventRequest event, com.fasterxml.jackson.databind.node.ObjectNode payload) {
            payload.put("featureField", "custom");
          }
        };
    var features =
        java.util.List.<com.registry.telephony.features.ServicePayloadMapper>of(
            feature, new com.registry.telephony.features.callback.CallbackPayloadMapper());
    var classifier = new SubmissionClassifier(features);
    var e = event("test-service");
    e.setCallerNumber("+251911000111");
    classifier.normalize(e);
    var payload =
        new SubmissionPayloadFactory(new com.fasterxml.jackson.databind.ObjectMapper(), features)
            .create(e);
    assertEquals("TEST_REQUEST", payload.path("submissionType").asText());
    assertEquals("custom", payload.path("featureField").asText());
    assertFalse(classifier.requiresRecording(e));
  }
}
