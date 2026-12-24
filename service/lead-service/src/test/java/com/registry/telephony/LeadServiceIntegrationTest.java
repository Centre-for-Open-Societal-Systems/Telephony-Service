package com.registry.telephony;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.config.TelephonyProperties;
import com.registry.telephony.handlers.WavRecordingValidatorTest;
import com.registry.telephony.persistence.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;

/** Actual HTTP + PostgreSQL + Flyway tests. Use an isolated TEST_DATABASE_URL, never production. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "TEST_DATABASE_URL", matches = ".+")
class LeadServiceIntegrationTest {
  private static final String URL = System.getenv("TEST_DATABASE_URL");
  private static final String USER =
      System.getenv().getOrDefault("TEST_DATABASE_USER", "telephony_test");
  private static final String PASSWORD = System.getenv().getOrDefault("TEST_DATABASE_PASSWORD", "");
  private static final String SCHEMA =
      "telephony_it_" + UUID.randomUUID().toString().replace("-", "");
  private static HttpServer central;
  private static ExecutorService centralThreads;
  private static final AtomicInteger requests = new AtomicInteger();
  private static final AtomicInteger responseStatus = new AtomicInteger(200);
  private static final AtomicBoolean invalidGrievanceReceipt = new AtomicBoolean();
  private static final AtomicBoolean invalidCreditReceipt = new AtomicBoolean();
  private static final AtomicReference<String> body = new AtomicReference<>();
  private static final AtomicReference<String> path = new AtomicReference<>();
  private static final AtomicReference<String> contentType = new AtomicReference<>();
  private static final AtomicReference<String> idempotency = new AtomicReference<>();
  private static final AtomicReference<String> apiKey = new AtomicReference<>();
  private static final Set<String> accepted = ConcurrentHashMap.newKeySet();
  private static volatile CountDownLatch entered, release;
  private static String centralUrl;
  private static String grievanceUrl;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) throws Exception {
    try (var c = DriverManager.getConnection(URL, USER, PASSWORD);
        var s = c.createStatement()) {
      s.execute("CREATE SCHEMA " + SCHEMA);
    }
    central = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    centralThreads = Executors.newCachedThreadPool();
    central.setExecutor(centralThreads);
    com.sun.net.httpserver.HttpHandler receive = exchange -> {
          byte[] bytes = exchange.getRequestBody().readAllBytes();
          requests.incrementAndGet();
          body.set(new String(bytes, StandardCharsets.ISO_8859_1));
          path.set(exchange.getRequestURI().getPath());
          contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
          String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
          idempotency.set(key);
          apiKey.set(exchange.getRequestHeaders().getFirst("X-Test-Api-Key"));
          CountDownLatch waiting = entered, gate = release;
          if (waiting != null) waiting.countDown();
          if (gate != null)
            try {
              gate.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
              Thread.currentThread().interrupt();
            }
          int status = responseStatus.get();
          if (status >= 200 && status < 300) accepted.add(key);
          String receipt = "{\"status\":\"accepted\"}";
          if ("/grievance/v1/create".equals(exchange.getRequestURI().getPath())
              && !invalidGrievanceReceipt.get()) {
            receipt = "{\"result\":{\"grievanceId\":\"test-grievance\",\"audio_object_key\":\"test.wav\","
                + "\"audio_url\":\"https://example.test/test.wav\",\"audio_size\":16044}}";
          }
          if ("/leads/v1/initiate".equals(exchange.getRequestURI().getPath())
              && contentType.get().startsWith("multipart/form-data;")) {
            if (invalidCreditReceipt.get()) {
              receipt = "{\"result\":{\"leadId\":\"test-credit\"}}";
            } else {
              long size = new ObjectMapper().readTree(formValue("metadata"))
                  .path("recording").path("sizeBytes").asLong();
              receipt = "{\"result\":{\"leadId\":\"test-credit\",\"audio_object_key\":\"test.wav\","
                  + "\"audio_url\":\"https://example.test/test.wav\",\"audio_size\":" + size + "}}";
            }
          }
          byte[] reply = receipt.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, reply.length);
          exchange.getResponseBody().write(reply);
          exchange.close();
        };
    central.createContext("/leads/v1/initiate", receive);
    central.createContext("/grievance/v1/create", receive);
    central.start();
    String base = "http://127.0.0.1:" + central.getAddress().getPort();
    centralUrl = base + "/leads/v1/initiate";
    grievanceUrl = base + "/grievance/v1/create";
    registry.add("spring.datasource.url", () -> URL);
    registry.add("spring.datasource.username", () -> USER);
    registry.add("spring.datasource.password", () -> PASSWORD);
    registry.add("spring.datasource.hikari.schema", () -> SCHEMA);
    registry.add("spring.jpa.properties.hibernate.default_schema", () -> SCHEMA);
    registry.add("spring.flyway.schemas", () -> SCHEMA);
    registry.add("spring.flyway.default-schema", () -> SCHEMA);
    registry.add("telephony.lead-registry.url", () -> centralUrl);
    registry.add("telephony.grievance-registry.url", () -> grievanceUrl);
    registry.add("telephony.recording-upload-token", () -> "test-secret");
    registry.add("telephony.dispatch.sweeper-enabled", () -> false);
    registry.add("telephony.lead-context-allowlist", () -> "public");
  }

  @Autowired TestRestTemplate http;
  @Autowired ObjectMapper json;
  @Autowired CallLeadIngestLogRepository leads;
  @Autowired CallEventLogRepository events;
  @Autowired TelephonyProperties properties;
  @LocalServerPort int port;

  @BeforeEach
  void reset() {
    http.getRestTemplate()
        .setRequestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory());
    leads.deleteAll();
    events.deleteAll();
    requests.set(0);
    responseStatus.set(200);
    invalidGrievanceReceipt.set(false);
    invalidCreditReceipt.set(false);
    body.set(null);
    path.set(null);
    contentType.set(null);
    idempotency.set(null);
    apiKey.set(null);
    accepted.clear();
    entered = null;
    release = null;
    properties.getLeadRegistry().setUrl(centralUrl);
    properties.getLeadRegistry().setApiKeyHeader("");
    properties.getLeadRegistry().setApiKeyValue("");
    properties.getGrievanceRegistry().setUrl(grievanceUrl);
    properties.getGrievanceRegistry().setApiKeyHeader("");
    properties.getGrievanceRegistry().setApiKeyValue("");
  }

  @AfterAll
  static void stop() throws Exception {
    if (central != null) central.stop(0);
    if (centralThreads != null) centralThreads.shutdownNow();
    if (URL != null)
      try (var c = DriverManager.getConnection(URL, USER, PASSWORD);
          var s = c.createStatement()) {
        s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
      }
  }

  @Test
  void jsonCreditAndCallbackReachCentralWithStableIdentity() throws Exception {
    var credit = event("access-to-credit");
    assertEquals(200, postEvent(credit).getStatusCode().value());
    awaitSent(credit.getUniqueId());
    assertEquals("/leads/v1/initiate", path.get());
    assertTrue(contentType.get().startsWith("application/json"));
    assertTrue(body.get().contains("CREDIT_REQUEST"));
    assertEquals(credit.getUniqueId(), idempotency.get());
    var callback = event(null);
    callback.setCallbackReason("MENU_TIMEOUT");
    assertEquals(200, postEvent(callback).getStatusCode().value());
    awaitSent(callback.getUniqueId());
    assertEquals("/leads/v1/initiate", path.get());
    assertTrue(body.get().contains("CALLBACK_REQUEST"));
    assertTrue(body.get().contains("MENU_TIMEOUT"));
    assertEquals(2, accepted.size());
  }

  @Test
  void hangupThenUploadAndDuplicateProduceOneGrievance() throws Exception {
    properties.getGrievanceRegistry().setApiKeyHeader("X-Test-Api-Key");
    properties.getGrievanceRegistry().setApiKeyValue("test-api-key");
    var event = event("access-to-grievance");
    assertEquals(200, postEvent(event).getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.WAITING_FOR_RECORDING, row(event).getProcessingStatus());
    assertEquals(0, requests.get());
    var result = upload(event, "test-secret");
    assertEquals(200, result.getStatusCode().value(), result.getBody());
    assertEquals(CallLeadProcessingStatus.SENT, row(event).getProcessingStatus());
    assertEquals("/grievance/v1/create", path.get());
    assertTrue(contentType.get().startsWith("multipart/form-data;"));
    var names = Pattern.compile("\\bname=\"([^\"]+)\"").matcher(body.get()).results()
        .map(m -> m.group(1)).toList();
    assertEquals(List.of("phone_number", "country_code", "description", "timestamp", "file"), names);
    assertEquals("911000111", formValue("phone_number"));
    assertEquals("+251", formValue("country_code"));
    assertEquals(event.getTimestamp(), formValue("timestamp"));
    assertEquals(event.getUniqueId(), idempotency.get());
    assertEquals("test-api-key", apiKey.get());
    assertTrue(body.get().contains("filename=\"" + event.getUniqueId() + ".wav\""));
    assertTrue(body.get().contains("Content-Type: audio/wav"));
    assertTrue(body.get().contains("RIFF"));
    assertTrue(formValue("description").contains("NO_SPEECH"));
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals(1, requests.get());
  }

  @Test
  void recordingUploadWithoutARecordingServiceIsRejected() throws Exception {
    var event = event("access-to-grievance");
    event.setServiceId(null);
    assertEquals(400, upload(event, "test-secret").getStatusCode().value());
    assertEquals(0, requests.get());
    assertEquals(0, leads.count());
  }

  @Test
  void creditHangupAndSilentRecordingProduceOneMultipartRequest() throws Exception {
    properties.getLeadRegistry().setApiKeyHeader("X-Test-Api-Key");
    properties.getLeadRegistry().setApiKeyValue("credit-test-key");
    var event = creditRecording();
    assertEquals(200, postEvent(event).getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.WAITING_FOR_RECORDING, row(event).getProcessingStatus());
    assertEquals(0, requests.get());

    var result = upload(event, "test-secret");
    assertEquals(200, result.getStatusCode().value(), result.getBody());
    assertEquals(CallLeadProcessingStatus.SENT, row(event).getProcessingStatus());
    assertEquals("/leads/v1/initiate", path.get());
    assertTrue(contentType.get().startsWith("multipart/form-data;"));
    var names = Pattern.compile("\\bname=\"([^\"]+)\"").matcher(body.get()).results()
        .map(m -> m.group(1)).toList();
    assertEquals(List.of("metadata", "file"), names);
    var metadata = json.readTree(formValue("metadata"));
    assertEquals("CREDIT_REQUEST", metadata.path("submissionType").asText());
    assertEquals("access-to-credit", metadata.path("serviceId").asText());
    assertEquals(event.getCallerNumber(), metadata.path("phone_number").asText());
    assertEquals(event.getUniqueId(), metadata.path("recordingId").asText());
    assertEquals("NO_SPEECH", metadata.path("voiceStatus").asText());
    assertEquals("SILENCE_TIMEOUT", metadata.path("finishReason").asText());
    assertEquals(16044, metadata.path("recording").path("sizeBytes").asLong());
    assertEquals(event.getUniqueId(), idempotency.get());
    assertEquals("credit-test-key", apiKey.get());
    assertTrue(body.get().contains("Content-Type: application/json"));
    assertTrue(body.get().contains("Content-Type: audio/wav"));
    assertTrue(body.get().contains("RIFF"));
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals(1, requests.get());
    assertEquals(1, leads.count());
  }

  @Test
  void spokenCreditRecordingCanArriveBeforeHangup() throws Exception {
    var event = creditRecording();
    event.setVoiceStatus("SPEECH_DETECTED");
    event.setFinishReason("DTMF");
    var audio = WavRecordingValidatorTest.wav(1_120_000);
    event.setRecording(WavRecordingValidatorTest.metadata(audio.length, 70.0));
    assertEquals(200, upload(event, "test-secret", audio).getStatusCode().value());
    assertEquals(200, postEvent(event).getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.SENT, row(event).getProcessingStatus());
    assertEquals("SPEECH_DETECTED", json.readTree(formValue("metadata")).path("voiceStatus").asText());
    assertTrue(body.get().contains(new String(audio, StandardCharsets.ISO_8859_1)));
    assertEquals(1, requests.get());
    assertEquals(1, leads.count());
  }

  @Test
  void creditRecordingRequiresStoredAudioReceiptAndRetainsRetryState() throws Exception {
    var event = creditRecording();
    responseStatus.set(500);
    assertEquals(502, upload(event, "test-secret").getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.WAITING_FOR_RECORDING, row(event).getProcessingStatus());
    responseStatus.set(200);
    invalidCreditReceipt.set(true);
    assertEquals(502, upload(event, "test-secret").getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.WAITING_FOR_RECORDING, row(event).getProcessingStatus());
    assertEquals(200, postEvent(event).getStatusCode().value());
    invalidCreditReceipt.set(false);
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.SENT, row(event).getProcessingStatus());
    assertEquals(event.getUniqueId(), idempotency.get());
    assertEquals(3, requests.get());
  }

  @Test
  void creditCaptureFailureCanStillCreateOneJsonLead() throws Exception {
    var event = creditRecording();
    event.setCaptureStatus("FAILED");
    event.setCaptureError("RECORDING_START_FAILED");
    event.setRecording(null);
    assertEquals(200, postEvent(event).getStatusCode().value());
    awaitSent(event.getUniqueId());
    assertEquals("/leads/v1/initiate", path.get());
    assertTrue(contentType.get().startsWith("application/json"));
    var payload = json.readTree(body.get());
    assertEquals("CREDIT_REQUEST", payload.path("submissionType").asText());
    assertEquals("FAILED", payload.path("captureStatus").asText());
    assertEquals("RECORDING_START_FAILED", payload.path("captureError").asText());
    assertFalse(payload.has("recordingId"));
    assertNull(row(event).getRecordingId());
    assertTrue(events.findAll().stream().anyMatch(e ->
        e.isActionable() && "CAPTURE_FAILED".equals(e.getAuditFlag())));
    assertEquals(200, postEvent(event).getStatusCode().value());
    assertEquals(1, requests.get());
  }

  @Test
  void pendingCreditRecordingCanFallbackAfterConfirmedCaptureFailure() throws Exception {
    var event = creditRecording();
    event.setCaptureStatus("RECORDING");
    event.setRecording(null);
    assertEquals(200, postEvent(event).getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.WAITING_FOR_RECORDING, row(event).getProcessingStatus());
    assertEquals(0, requests.get());
    event.setCaptureStatus("FAILED");
    event.setCaptureError("RECORDING_CLOSE_UNCONFIRMED");
    assertEquals(200, postEvent(event).getStatusCode().value());
    awaitSent(event.getUniqueId());
    assertNull(row(event).getRecordingId());
    assertTrue(contentType.get().startsWith("application/json"));
    // A delayed replay of the earlier hangup must not reopen the recording.
    event.setCaptureStatus("RECORDING");
    assertEquals(200, postEvent(event).getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.SENT, row(event).getProcessingStatus());
    assertEquals(1, requests.get());
  }

  @Test
  void existingJsonCreditCannotAcknowledgeAnUnstoredRecording() throws Exception {
    var event = event("access-to-credit");
    assertEquals(200, postEvent(event).getStatusCode().value());
    awaitSent(event.getUniqueId());
    setCompletedRecording(event);
    assertEquals(409, upload(event, "test-secret").getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.SENT, row(event).getProcessingStatus());
    assertEquals(1, requests.get());
    assertNull(row(event).getRecordingSha256());
  }

  @Test
  void existingLegacyCreditCannotAcknowledgeAnUnstoredRecording() throws Exception {
    var event = event("access-to-credit");
    event.setSchemaVersion(null);
    assertEquals(200, postEvent(event).getStatusCode().value());
    awaitSent(event.getUniqueId());
    sql("UPDATE " + SCHEMA + ".telephony_call_lead_ingest_log"
        + " SET schema_version = NULL, service_id = NULL, submission_type = NULL");
    event.setSchemaVersion(2);
    setCompletedRecording(event);
    assertEquals(409, upload(event, "test-secret").getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.SENT, row(event).getProcessingStatus());
    assertEquals(1, requests.get());
    assertNull(row(event).getRecordingSha256());
  }

  @Test
  void creditRecordingIsNotDowngradedAfterDeliveryHasBeenAttempted() throws Exception {
    var event = creditRecording();
    responseStatus.set(500);
    assertEquals(502, upload(event, "test-secret").getStatusCode().value());
    event.setCaptureStatus("FAILED");
    event.setRecording(null);
    assertEquals(409, postEvent(event).getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.WAITING_FOR_RECORDING, row(event).getProcessingStatus());
    assertEquals(1, requests.get());
  }

  @Test
  void creditRecordingRequiresFinalizedCaptureAndEnforcesAudioLimit() throws Exception {
    var event = creditRecording();
    event.setCaptureStatus("RECORDING");
    assertEquals(400, upload(event, "test-secret").getStatusCode().value());
    event.setCaptureStatus("COMPLETE");
    var audio = WavRecordingValidatorTest.wav(10_000_000);
    event.setRecording(WavRecordingValidatorTest.metadata(audio.length, 625.0));
    assertEquals(413, upload(event, "test-secret", audio).getStatusCode().value());
    assertEquals(0, requests.get());
  }

  @Test
  void invalidGrievancePhoneIsRejectedBeforeClaimingDelivery() throws Exception {
    var event = event("access-to-grievance");
    event.setCallerNumber("+123456");
    assertEquals(422, upload(event, "test-secret").getStatusCode().value());
    assertEquals(0, requests.get());
    var row = row(event);
    assertEquals(CallLeadProcessingStatus.WAITING_FOR_RECORDING, row.getProcessingStatus());
    assertNull(row.getClaimToken());
  }

  @Test
  void uploadBeforeHangupDoesNotDispatchAgain() throws Exception {
    var event = event("access-to-grievance");
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals(200, postEvent(event).getStatusCode().value());
    assertEquals(1, requests.get());
    assertEquals(1, leads.count());
  }

  @Test
  void grievanceCanUseItsOwnEndpointWithoutACreditUrl() throws Exception {
    properties.getLeadRegistry().setUrl("");
    var event = event("access-to-grievance");
    event.setCallerNumber("0911000111");
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals("/grievance/v1/create", path.get());
    assertEquals("911000111", formValue("phone_number"));
    assertEquals("+251", formValue("country_code"));
  }

  @Test
  void grievanceSuccessRequiresAnAudioReceipt() throws Exception {
    var event = event("access-to-grievance");
    invalidGrievanceReceipt.set(true);
    assertEquals(502, upload(event, "test-secret").getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.WAITING_FOR_RECORDING, row(event).getProcessingStatus());
    invalidGrievanceReceipt.set(false);
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals(event.getUniqueId(), idempotency.get());
  }

  @Test
  void oversizedGrievanceAudioIsNeverForwarded() throws Exception {
    var event = event("access-to-grievance");
    var audio = WavRecordingValidatorTest.wav(10_000_000);
    event.setRecording(WavRecordingValidatorTest.metadata(audio.length, 625.0));
    assertEquals(413, upload(event, "test-secret", audio).getStatusCode().value());
    assertEquals(0, requests.get());
  }

  @Test
  void centralFailureRetainsWaitingStateAndRetryUsesSameKey() throws Exception {
    var event = event("access-to-grievance");
    responseStatus.set(500);
    assertEquals(502, upload(event, "test-secret").getStatusCode().value());
    assertEquals(CallLeadProcessingStatus.WAITING_FOR_RECORDING, row(event).getProcessingStatus());
    responseStatus.set(200);
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals(event.getUniqueId(), idempotency.get());
    assertEquals(2, requests.get());
  }

  @Test
  void simultaneousUploadsUseOneClaimAndOneCentralRequest() throws Exception {
    var event = event("access-to-grievance");
    entered = new CountDownLatch(1);
    release = new CountDownLatch(1);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      var first = executor.submit(() -> upload(event, "test-secret"));
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertEquals(409, upload(event, "test-secret").getStatusCode().value());
      assertEquals(1, requests.get());
      release.countDown();
      assertEquals(200, first.get(5, TimeUnit.SECONDS).getStatusCode().value());
      assertEquals(1, accepted.size());
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void invalidTokenIdsCallerAndMissingDestinationNeverAcknowledgeAudio() throws Exception {
    var event = event("access-to-grievance");
    assertEquals(401, upload(event, "wrong").getStatusCode().value());
    var mismatched = event("access-to-grievance");
    mismatched.setRecordingId(UUID.randomUUID().toString());
    assertEquals(400, upload(mismatched, "test-secret").getStatusCode().value());
    var withheld = event("access-to-grievance");
    withheld.setCallerNumber("anonymous");
    assertEquals(422, upload(withheld, "test-secret").getStatusCode().value());
    assertTrue(events.findAll().stream().anyMatch(e -> "INVALID_CALLER".equals(e.getAuditFlag())));
    assertEquals(0, leads.count());
    properties.getGrievanceRegistry().setUrl("");
    assertEquals(503, upload(event, "test-secret").getStatusCode().value());
    assertEquals(0, requests.get());
  }

  @Test
  void captureFailureIsAuditedWithoutAnUnfinishableLead() {
    var event = event("access-to-grievance");
    event.setCaptureStatus("FAILED");
    event.setCaptureError("disk full");
    assertEquals(200, postEvent(event).getStatusCode().value());
    assertEquals(0, leads.count());
    assertEquals("CAPTURE_FAILED", events.findAll().get(0).getAuditFlag());
  }

  @Test
  void recordingReplayCannotChangeAudioOrBusinessMetadata() throws Exception {
    var event = event("access-to-grievance");
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    event.setVoiceStatus("SPEECH_DETECTED");
    assertEquals(409, upload(event, "test-secret").getStatusCode().value());
    event.setVoiceStatus("NO_SPEECH");
    event.setCallerNumber("+251911999999");
    assertEquals(409, upload(event, "test-secret").getStatusCode().value());
    assertEquals(1, requests.get());
  }

  @Test
  void databaseFailureAfterCentralAckReturnsNon2xxAndRetryIsIdempotent() throws Exception {
    var event = event("access-to-grievance");
    sql(
        "ALTER TABLE "
            + SCHEMA
            + ".telephony_call_lead_ingest_log ADD CONSTRAINT test_reject_sent"
            + " CHECK(processing_status <> 'SENT')");
    try {
      assertEquals(502, upload(event, "test-secret").getStatusCode().value());
      assertEquals(1, accepted.size());
      assertEquals(
          CallLeadProcessingStatus.WAITING_FOR_RECORDING, row(event).getProcessingStatus());
    } finally {
      sql(
          "ALTER TABLE "
              + SCHEMA
              + ".telephony_call_lead_ingest_log DROP CONSTRAINT test_reject_sent");
    }
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals(2, requests.get());
    assertEquals(1, accepted.size());
  }

  @Test
  void legacyEventStillSendsOriginalMissedCallPayload() throws Exception {
    var event = event(null);
    event.setSchemaVersion(null);
    assertEquals(200, postEvent(event).getStatusCode().value());
    awaitSent(event.getUniqueId());
    assertTrue(body.get().contains("MissedCall-Campaign"));
    assertFalse(body.get().contains("schemaVersion"));
    assertFalse(body.get().contains("submissionType"));
  }

  private CallEventRequest event(String service) {
    var event = new CallEventRequest();
    event.setSchemaVersion(2);
    event.setUniqueId(UUID.randomUUID().toString());
    event.setServiceId(service);
    event.setCallerNumber("+251911000111");
    event.setCalledNumber("+251712345678");
    event.setContext("public");
    event.setTimestamp(Instant.now().toString());
    event.setEventType("CALL_HANGUP");
    event.setIvrLanguage("AM");
    if ("access-to-grievance".equals(service)) setCompletedRecording(event);
    return event;
  }

  private CallEventRequest creditRecording() {
    var event = event("access-to-credit");
    setCompletedRecording(event);
    return event;
  }

  private void setCompletedRecording(CallEventRequest event) {
    event.setRecordingId(event.getUniqueId());
    event.setVoiceStatus("NO_SPEECH");
    event.setFinishReason("SILENCE_TIMEOUT");
    event.setCaptureStatus("COMPLETE");
    event.setRecording(WavRecordingValidatorTest.metadata(16044, 1.0));
  }

  private ResponseEntity<String> postEvent(CallEventRequest event) {
    return http.postForEntity("/api/v1/call-events", event, String.class);
  }

  private ResponseEntity<String> upload(CallEventRequest event, String token) throws Exception {
    return upload(event, token, WavRecordingValidatorTest.wav(16000));
  }

  private ResponseEntity<String> upload(CallEventRequest event, String token, byte[] audio)
      throws Exception {
    var parts = new LinkedMultiValueMap<String, Object>();
    var jsonHeaders = new HttpHeaders();
    jsonHeaders.setContentType(MediaType.APPLICATION_JSON);
    parts.add("metadata", new HttpEntity<>(event, jsonHeaders));
    var audioHeaders = new HttpHeaders();
    audioHeaders.setContentType(MediaType.parseMediaType("audio/wav"));
    var resource =
        new ByteArrayResource(audio) {
          public String getFilename() {
            return "recording.wav";
          }
        };
    parts.add("recording", new HttpEntity<>(resource, audioHeaders));
    var headers = new HttpHeaders();
    headers.setContentType(MediaType.MULTIPART_FORM_DATA);
    headers.setBearerAuth(token);
    return http.exchange(
        "/api/v1/recordings/" + event.getUniqueId(),
        HttpMethod.PUT,
        new HttpEntity<>(parts, headers),
        String.class);
  }

  private static String formValue(String name) {
    var pattern = Pattern.compile("\\bname=\"" + name + "\"(?:\\r\\n[^\\r\\n]+)*\\r\\n\\r\\n([^\\r\\n]*)");
    var match = pattern.matcher(body.get());
    assertTrue(match.find(), "Missing multipart field " + name);
    return match.group(1);
  }

  private CallLeadIngestLog row(CallEventRequest event) {
    return leads.findByIdempotencyKey(event.getUniqueId()).orElseThrow();
  }

  private void awaitSent(String key) throws Exception {
    for (int i = 0; i < 100; i++) {
      var row = leads.findByIdempotencyKey(key);
      if (row.isPresent() && row.get().getProcessingStatus() == CallLeadProcessingStatus.SENT)
        return;
      Thread.sleep(25);
    }
    fail("Submission was not sent: " + key);
  }

  private static void sql(String statement) throws Exception {
    try (var c = DriverManager.getConnection(URL, USER, PASSWORD);
        var s = c.createStatement()) {
      s.execute(statement);
    }
  }
}
