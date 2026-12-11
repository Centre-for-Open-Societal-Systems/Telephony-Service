package com.registry.telephony.features.grievance;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.registry.telephony.config.TelephonyProperties;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

class GrievanceRegistryClientTest {
  private final GrievanceRegistryClient client =
      new GrievanceRegistryClient(new TelephonyProperties(), new RestTemplate(), new ObjectMapper());

  @Test
  void acceptsTheCentralStoredAudioReceipt() {
    assertTrue(client.storedAudio(
        "{\"result\":{\"grievanceId\":\"g-1\",\"audio_object_key\":\"a.wav\","
            + "\"audio_url\":\"https://example.test/a.wav\",\"audio_size\":16044}}"));
    assertFalse(client.storedAudio(
        "{\"result\":{\"grievanceId\":\"g-1\",\"audio_object_key\":\"a.wav\","
            + "\"audio_url\":\"https://example.test/a.wav\",\"audio_size\":0}}"));
  }

  @Test
  void acceptsAnOanCaseThatListsItsStoredAudio() {
    assertTrue(client.storedAudio(oan("true",
        "[{\"attachment\":\"GA-1\",\"mime_type\":\"audio/wav\",\"size_bytes\":16044}]")));
  }

  @Test
  void acceptsAnOanReplayOfACaseAnEarlierDeliveryFiled() {
    assertTrue(client.storedAudio(oan("false", "[]")));
  }

  @Test
  void refusesAnOanCaseWithoutAudio() {
    assertFalse(client.storedAudio(oan("true", "[]")));
    assertFalse(client.storedAudio(oan("true",
        "[{\"attachment\":\"GA-1\",\"mime_type\":\"application/pdf\",\"size_bytes\":100}]")));
    assertFalse(client.storedAudio(oan("true",
        "[{\"attachment\":\"GA-1\",\"mime_type\":\"audio/wav\",\"size_bytes\":0}]")));
  }

  @Test
  void refusesErrorsAndBodiesWithoutATicket() {
    assertFalse(client.storedAudio(
        "{\"status\":\"error\",\"data\":{\"ticket_number\":\"GRV-1\",\"created\":false}}"));
    assertFalse(client.storedAudio("{\"status\":\"success\",\"data\":{\"created\":false}}"));
    assertFalse(client.storedAudio("{\"status\":\"accepted\"}"));
    assertFalse(client.storedAudio("not json"));
  }

  private static String oan(String created, String attachments) {
    return "{\"status\":\"success\",\"message\":\"Grievance submitted successfully\",\"data\":{"
        + "\"ticket_number\":\"GRV-2026-000123\",\"status\":\"Submitted\",\"created\":" + created
        + ",\"attachments\":" + attachments + "}}";
  }
}
