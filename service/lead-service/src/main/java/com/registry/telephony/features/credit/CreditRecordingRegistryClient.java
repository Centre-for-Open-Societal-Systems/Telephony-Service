package com.registry.telephony.features.credit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.registry.telephony.config.TelephonyProperties;
import com.registry.telephony.features.RecordingDelivery;
import com.registry.telephony.features.StoredAudioReceipt;
import com.registry.telephony.job.RecordingMultipartClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Multipart credit requests to the central Leads API intake. */
@Component
@Slf4j
public class CreditRecordingRegistryClient implements RecordingDelivery {
  private static final long MAX_AUDIO_BYTES = 10_000_000L;
  private final TelephonyProperties.LeadRegistry settings;
  private final RecordingMultipartClient multipart;
  private final ObjectMapper json;

  public CreditRecordingRegistryClient(
      TelephonyProperties properties, RecordingMultipartClient multipart, ObjectMapper json) {
    this.settings = properties.getLeadRegistry();
    this.multipart = multipart;
    this.json = json;
  }

  @Override
  public String serviceId() {
    return CreditPayloadMapper.SERVICE_ID;
  }

  @Override
  public boolean configured() {
    return settings.getUrl() != null && !settings.getUrl().isBlank();
  }

  @Override
  public void validateSize(long size) {
    if (size > MAX_AUDIO_BYTES)
      throw new ResponseStatusException(
          HttpStatus.PAYLOAD_TOO_LARGE, "Credit audio exceeds the 10 MB intake limit");
  }

  @Override
  public PreparedRecording prepare(JsonNode payload) {
    return (recording, leadId) -> post(payload, recording, leadId);
  }

  private String post(JsonNode payload, MultipartFile recording, String leadId) {
    var metadataHeaders = new HttpHeaders();
    metadataHeaders.setContentType(MediaType.APPLICATION_JSON);
    var parts = new LinkedMultiValueMap<String, Object>();
    parts.add("metadata", new HttpEntity<>(payload, metadataHeaders));

    var response = multipart.post(settings, parts, recording, leadId);
    String body = response.getBody();
    JsonNode receipt = StoredAudioReceipt.parse(json, body, "leadId");
    if (!response.getStatusCode().is2xxSuccessful() || receipt == null)
      throw new IllegalStateException("Credit API did not return a stored-audio receipt");
    log.info("Credit API acknowledged recording callId={} httpStatus={} leadId={} audioBytes={}",
        leadId, response.getStatusCode().value(), receipt.path("leadId").asText(),
        receipt.path("audio_size").asLong());
    return body;
  }
}
