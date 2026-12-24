package com.registry.telephony.features.grievance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.registry.telephony.config.TelephonyProperties;
import com.registry.telephony.features.RecordingDelivery;
import com.registry.telephony.features.StoredAudioReceipt;
import com.registry.telephony.job.RecordingMultipartClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Sends audio to the grievance creation endpoint using its documented form fields. */
@Component
@Slf4j
public class GrievanceRegistryClient implements RecordingDelivery {
  private static final long MAX_AUDIO_BYTES = 10_000_000L;
  private static final PhoneNumberUtil PHONES = PhoneNumberUtil.getInstance();

  private final TelephonyProperties.GrievanceRegistry settings;
  private final RecordingMultipartClient multipart;
  private final ObjectMapper json;

  public GrievanceRegistryClient(
      TelephonyProperties properties,
      RecordingMultipartClient multipart,
      ObjectMapper json) {
    this.settings = properties.getGrievanceRegistry();
    this.multipart = multipart;
    this.json = json;
  }

  @Override
  public String serviceId() {
    return GrievancePayloadMapper.SERVICE_ID;
  }

  @Override
  public boolean configured() {
    return settings.getUrl() != null && !settings.getUrl().isBlank();
  }

  @Override
  public void validateSize(long size) {
    if (size > MAX_AUDIO_BYTES) {
      throw new ResponseStatusException(
          HttpStatus.PAYLOAD_TOO_LARGE, "Grievance audio exceeds the Leads API's 10 MB limit");
    }
  }

  @Override
  public PreparedRecording prepare(JsonNode payload) {
    Form form = form(payload);
    return (recording, leadId) -> post(form, recording, leadId);
  }

  private Form form(JsonNode payload) {
    try {
      var number = PHONES.parse(payload.path("phone_number").asText(), settings.getDefaultRegion());
      if (PHONES.isPossibleNumber(number)) {
        String description = "Recorded via the telephony IVR. Voice status: "
            + payload.path("voiceStatus").asText() + ". Call ID: " + payload.path("callId").asText() + ".";
        return new Form(
            PHONES.getNationalSignificantNumber(number), "+" + number.getCountryCode(),
            description, payload.path("callStartTime").asText());
      }
    } catch (NumberParseException ignored) {
      // Keep the recording with its original caller metadata for review.
    }
    throw new ResponseStatusException(
        HttpStatus.UNPROCESSABLE_ENTITY, "Caller number cannot be split into a country code and local number");
  }

  private String post(Form form, MultipartFile recording, String leadId) {
    var parts = new LinkedMultiValueMap<String, Object>();
    parts.add("phone_number", form.phoneNumber());
    parts.add("country_code", form.countryCode());
    parts.add("description", form.description());
    parts.add("timestamp", form.timestamp());

    var reply = multipart.post(settings, parts, recording, leadId);
    String body = reply.getBody();
    JsonNode receipt = StoredAudioReceipt.parse(json, body, "grievanceId");
    if (!reply.getStatusCode().is2xxSuccessful() || receipt == null) {
      throw new IllegalStateException("Grievance API did not return a stored-audio receipt");
    }
    log.info("Grievance API acknowledged callId={} httpStatus={} grievanceId={} audioBytes={}",
        leadId, reply.getStatusCode().value(), receipt.path("grievanceId").asText(),
        receipt.path("audio_size").asLong());
    return body;
  }

  private record Form(String phoneNumber, String countryCode, String description, String timestamp) {}
}
