package com.registry.telephony.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.registry.telephony.config.TelephonyProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/** JSON submissions to the central Leads API. */
@Component
@Slf4j
public class CentralLeadClient {
  private final TelephonyProperties properties;
  private final RestTemplate rest;

  public CentralLeadClient(
      TelephonyProperties properties,
      @Qualifier("restTemplate") RestTemplate rest) {
    this.properties = properties;
    this.rest = rest;
  }

  public boolean configured() {
    return properties.getLeadRegistry().getUrl() != null
        && !properties.getLeadRegistry().getUrl().isBlank();
  }

  public String postJson(JsonNode metadata, String leadId) {
    HttpHeaders headers = headers(leadId);
    headers.setContentType(MediaType.APPLICATION_JSON);
    ResponseEntity<String> response =
        rest.postForEntity(
            properties.getLeadRegistry().getUrl(),
            new HttpEntity<>(metadata, headers),
            String.class);
    requireSuccess(response);
    log.info("Lead API acknowledged callId={} httpStatus={}", leadId, response.getStatusCode().value());
    return response.getBody();
  }

  private HttpHeaders headers(String leadId) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("Idempotency-Key", leadId);
    String name = properties.getLeadRegistry().getApiKeyHeader(),
        value = properties.getLeadRegistry().getApiKeyValue();
    if (name != null && !name.isBlank() && value != null && !value.isBlank())
      headers.set(name, value);
    return headers;
  }

  private static void requireSuccess(ResponseEntity<?> response) {
    if (!response.getStatusCode().is2xxSuccessful())
      throw new IllegalStateException("Central service did not acknowledge submission");
  }
}
