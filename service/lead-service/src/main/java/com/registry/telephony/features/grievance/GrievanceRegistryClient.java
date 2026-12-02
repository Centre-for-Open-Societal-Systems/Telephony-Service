package com.registry.telephony.features.grievance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.registry.telephony.config.TelephonyProperties;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.AbstractResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Sends audio to the grievance creation endpoint using its documented form fields. */
@Component
public class GrievanceRegistryClient {
  private static final long MAX_AUDIO_BYTES = 10_000_000L;
  private static final PhoneNumberUtil PHONES = PhoneNumberUtil.getInstance();

  private final TelephonyProperties.GrievanceRegistry settings;
  private final RestTemplate rest;
  private final ObjectMapper json;

  public GrievanceRegistryClient(
      TelephonyProperties properties,
      @Qualifier("recordingRestTemplate") RestTemplate rest,
      ObjectMapper json) {
    this.settings = properties.getGrievanceRegistry();
    this.rest = rest;
    this.json = json;
  }

  public boolean configured() {
    return settings.getUrl() != null && !settings.getUrl().isBlank();
  }

  public void validateSize(long size) {
    if (size > MAX_AUDIO_BYTES) {
      throw new ResponseStatusException(
          HttpStatus.PAYLOAD_TOO_LARGE, "Grievance audio exceeds the Leads API's 10 MB limit");
    }
  }

  public Form form(JsonNode payload) {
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

  public String post(Form form, MultipartFile recording, String leadId) {
    var parts = new LinkedMultiValueMap<String, Object>();
    parts.add("phone_number", form.phoneNumber());
    parts.add("country_code", form.countryCode());
    parts.add("description", form.description());
    parts.add("timestamp", form.timestamp());

    var fileHeaders = new HttpHeaders();
    fileHeaders.setContentType(MediaType.parseMediaType("audio/wav"));
    var wav = new AbstractResource() {
      @Override
      public String getDescription() {
        return "Request-scoped grievance recording";
      }

      @Override
      public InputStream getInputStream() throws IOException {
        return recording.getInputStream();
      }

      @Override
      public long contentLength() {
        return recording.getSize();
      }

      @Override
      public String getFilename() {
        return leadId + ".wav";
      }
    };
    parts.add("file", new HttpEntity<>(wav, fileHeaders));

    var headers = new HttpHeaders();
    headers.setContentType(MediaType.MULTIPART_FORM_DATA);
    headers.set("Idempotency-Key", leadId);
    String keyHeader = settings.getApiKeyHeader();
    String keyValue = settings.getApiKeyValue();
    if (keyHeader != null && !keyHeader.isBlank() && keyValue != null && !keyValue.isBlank()) {
      headers.set(keyHeader, keyValue);
    }

    var reply = rest.postForEntity(settings.getUrl(), new HttpEntity<>(parts, headers), String.class);
    String body = reply.getBody();
    if (!reply.getStatusCode().is2xxSuccessful() || body == null || !storedAudio(body)) {
      throw new IllegalStateException("Grievance API did not return a stored-audio receipt");
    }
    return body;
  }

  private boolean storedAudio(String body) {
    try {
      JsonNode document = json.readTree(body);
      if (document == null) return false;
      JsonNode result = document.path("result");
      return nonblankText(result, "grievanceId")
          && nonblankText(result, "audio_object_key")
          && nonblankText(result, "audio_url")
          && result.path("audio_size").asLong(0) > 0;
    } catch (JsonProcessingException e) {
      return false;
    }
  }

  private static boolean nonblankText(JsonNode node, String key) {
    JsonNode value = node.path(key);
    return value.isTextual() && !value.textValue().isBlank();
  }

  public record Form(String phoneNumber, String countryCode, String description, String timestamp) {}
}
