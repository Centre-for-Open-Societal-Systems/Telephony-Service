package com.registry.telephony.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestTemplate;

@Configuration
public class CoreBeans {

  @Bean
  public ObjectMapper objectMapper() {
    return new ObjectMapper()
        .registerModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
  }

  @Bean
  public RestTemplate restTemplate(
      org.springframework.boot.web.client.RestTemplateBuilder builder) {
    return builder
        .setConnectTimeout(java.time.Duration.ofSeconds(5))
        .setReadTimeout(java.time.Duration.ofSeconds(10))
        .build();
  }

  @Bean(name = "recordingRestTemplate")
  public RestTemplate recordingRestTemplate(
      org.springframework.boot.web.client.RestTemplateBuilder builder,
      @org.springframework.beans.factory.annotation.Value(
              "${telephony.recording-upload-read-timeout-seconds:300}")
          long timeout) {
    if (timeout <= 0)
      throw new IllegalArgumentException("Recording upload timeout must be positive");
    return builder
        .setConnectTimeout(java.time.Duration.ofSeconds(5))
        .setReadTimeout(java.time.Duration.ofSeconds(timeout))
        .build();
  }

  @Bean(name = "telephonyTransactionTemplate")
  public TransactionTemplate telephonyTransactionTemplate(PlatformTransactionManager txManager) {
    return new TransactionTemplate(txManager);
  }
}
