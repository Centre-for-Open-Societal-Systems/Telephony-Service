package com.registry.telephony.job;

import com.registry.telephony.config.TelephonyProperties;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.AbstractResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;

/** Shared multipart transport for recordings delivered to the central Leads API. */
@Component
public class RecordingMultipartClient {
  private final RestTemplate rest;

  public RecordingMultipartClient(@Qualifier("recordingRestTemplate") RestTemplate rest) {
    this.rest = rest;
  }

  public ResponseEntity<String> post(
      TelephonyProperties.LeadRegistry settings,
      MultiValueMap<String, Object> fields,
      MultipartFile recording,
      String leadId) {
    var parts = new LinkedMultiValueMap<>(fields);
    var fileHeaders = new HttpHeaders();
    fileHeaders.setContentType(MediaType.parseMediaType("audio/wav"));
    var wav = new AbstractResource() {
      @Override
      public String getDescription() {
        return "Request-scoped caller recording";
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
    parts.set("file", new HttpEntity<>(wav, fileHeaders));

    var headers = new HttpHeaders();
    headers.setContentType(MediaType.MULTIPART_FORM_DATA);
    headers.set("Idempotency-Key", leadId);
    String keyHeader = settings.getApiKeyHeader();
    String keyValue = settings.getApiKeyValue();
    if (keyHeader != null && !keyHeader.isBlank() && keyValue != null && !keyValue.isBlank()) {
      headers.set(keyHeader, keyValue);
    }

    return rest.postForEntity(settings.getUrl(), new HttpEntity<>(parts, headers), String.class);
  }
}
