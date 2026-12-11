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
  private static final AtomicReference<String> body = new AtomicReference<>();
  private static final AtomicReference<String> path = new AtomicReference<>();
  private static final AtomicReference<String> contentType = new AtomicReference<>();
  private static final AtomicReference<String> idempotency = new AtomicReference<>();
  private static final Set<String> accepted = ConcurrentHashMap.newKeySet();
  private static volatile CountDownLatch entered, release;
  private static String centralUrl;
  private static String grievanceUrl;
  // The OAN Grievance Service IVR webhook, as APISIX exposes it.
  private static final String OAN_GRIEVANCE_PATH = "/v1/webhooks/ivr/grievances";
  private static String oanGrievanceUrl;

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
          if (OAN_GRIEVANCE_PATH.equals(exchange.getRequestURI().getPath())
              && !invalidGrievanceReceipt.get()) {
            receipt = "{\"status\":\"success\",\"data\":{\"ticket_number\":\"GRV-2026-000001\","
                + "\"created\":true,\"attachments\":[{\"attachment\":\"GA-1\","
                + "\"mime_type\":\"audio/wav\",\"size_bytes\":16044}]}}";
          }
          byte[] reply = receipt.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, reply.length);
          exchange.getResponseBody().write(reply);
          exchange.close();
        };
    central.createContext("/leads/v1/initiate", receive);
    central.createContext("/grievance/v1/create", receive);
    central.createContext(OAN_GRIEVANCE_PATH, receive);
    central.start();
    String base = "http://127.0.0.1:" + central.getAddress().getPort();
    centralUrl = base + "/leads/v1/initiate";
    grievanceUrl = base + "/grievance/v1/create";
    oanGrievanceUrl = base + OAN_GRIEVANCE_PATH;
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
    body.set(null);
    path.set(null);
    contentType.set(null);
    idempotency.set(null);
    accepted.clear();
    entered = null;
    release = null;
    properties.getLeadRegistry().setUrl(centralUrl);
    properties.getGrievanceRegistry().setUrl(grievanceUrl);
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
    assertEquals(
        List.of("phone_number", "country_code", "description", "timestamp", "external_ref_id", "file"),
        names);
    assertEquals("911000111", formValue("phone_number"));
    assertEquals("+251", formValue("country_code"));
    assertEquals(event.getTimestamp(), formValue("timestamp"));
    assertEquals(event.getUniqueId(), formValue("external_ref_id"));
    assertEquals(event.getUniqueId(), idempotency.get());
    assertTrue(body.get().contains("RIFF"));
    assertTrue(formValue("description").contains("NO_SPEECH"));
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals(1, requests.get());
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
  void oanGrievanceWebhookReceiptCompletesTheRecording() throws Exception {
    properties.getGrievanceRegistry().setUrl(oanGrievanceUrl);
    var event = event("access-to-grievance");
    assertEquals(200, upload(event, "test-secret").getStatusCode().value());
    assertEquals(OAN_GRIEVANCE_PATH, path.get());
    assertEquals(event.getUniqueId(), formValue("external_ref_id"));
    assertEquals(CallLeadProcessingStatus.SENT, row(event).getProcessingStatus());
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
    if ("access-to-grievance".equals(service)) {
      event.setRecordingId(event.getUniqueId());
      event.setVoiceStatus("NO_SPEECH");
      event.setFinishReason("SILENCE_TIMEOUT");
      event.setCaptureStatus("COMPLETE");
      event.setRecording(WavRecordingValidatorTest.metadata(16044, 1.0));
    }
    return event;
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
