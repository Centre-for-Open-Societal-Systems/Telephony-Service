package com.telephony.event.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

class EventDeliveryServiceTest {
    @TempDir Path spool;
    private final ObjectMapper mapper = new ObjectMapper();

    private EventDeliveryService service(RestTemplate rest, int capacity) throws Exception {
        return new EventDeliveryService(rest, mapper, "http://lead-service:8080/", 1, 0, spool.toString(), capacity);
    }

    private Map<String, Object> event(String id) {
        return Map.of("eventType", "CALL_HANGUP", "uniqueId", id, "serviceId", "access-to-grievance");
    }

    @Test
    void failedDeliveryIsDurablyReplayedAndDeletedOnlyAfterSuccess() throws Exception {
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenThrow(new ResourceAccessException("offline"));
        EventDeliveryService service = service(rest, 10);
        try {
            service.publish(event("call-1"));
            await(() -> mockingDetails(rest).getInvocations().size() >= 1);
            assertEquals(1, readyCount());
            String json;
            try (var files = Files.list(spool)) { json = Files.readString(files.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow()); }
            assertEquals("call-1", mapper.readTree(json).get("uniqueId").asText());
            when(rest.postForEntity(anyString(), any(HttpEntity.class), eq(String.class)))
                    .thenReturn(ResponseEntity.ok("accepted"));
            await(() -> { service.retrySpooledEvents(); return readyCount() == 0; });
            verify(rest, atLeast(2)).postForEntity(eq("http://lead-service:8080/api/v1/call-events"), any(HttpEntity.class), eq(String.class));
        } finally { service.stop(); }
    }

    @Test
    void boundedQueueKeepsOverflowOnDiskAndEventuallyDeliversEveryEvent() throws Exception {
        RestTemplate rest = mock(RestTemplate.class);
        CountDownLatch started = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        when(rest.postForEntity(anyString(), any(HttpEntity.class), eq(String.class))).thenAnswer(invocation -> {
            started.countDown(); release.await(3, TimeUnit.SECONDS);
            successes.incrementAndGet(); return ResponseEntity.ok("accepted");
        });
        EventDeliveryService service = service(rest, 1);
        try {
            for (int i = 0; i < 12; i++) service.publish(event("call-" + i));
            assertTrue(started.await(1, TimeUnit.SECONDS));
            assertEquals(12, readyCount(), "The HTTP queue must not be the only copy of any event");
            release.countDown();
            await(() -> { service.retrySpooledEvents(); return readyCount() == 0; });
            assertEquals(12, successes.get());
        } finally { release.countDown(); service.stop(); }
    }

    @Test
    void malformedAndEmptySpoolFilesAreRetainedWhileHealthyEntriesReplay() throws Exception {
        Files.writeString(spool.resolve("empty.json"), "");
        Files.writeString(spool.resolve("bad.json"), "not json");
        Files.writeString(spool.resolve("valid.json"), mapper.writeValueAsString(event("valid")));
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(HttpEntity.class), eq(String.class))).thenReturn(ResponseEntity.ok("accepted"));
        EventDeliveryService service = service(rest, 10);
        try {
            service.retrySpooledEvents();
            await(() -> !Files.exists(spool.resolve("valid.json")));
            assertTrue(Files.exists(spool.resolve("empty.json")));
            assertTrue(Files.exists(spool.resolve("bad.json")));
            verify(rest, times(1)).postForEntity(anyString(), any(HttpEntity.class), eq(String.class));
        } finally { service.stop(); }
    }

    @Test
    void recoversCompleteTemporaryFileAfterCrashAndRetainsIncompleteFile() throws Exception {
        Files.writeString(spool.resolve("complete.json.tmp"), mapper.writeValueAsString(event("recovered")));
        Files.writeString(spool.resolve("partial.json.tmp"), "{\"eventType\":");
        EventDeliveryService service = service(mock(RestTemplate.class), 1);
        try {
            assertTrue(Files.exists(spool.resolve("complete.json")));
            assertFalse(Files.exists(spool.resolve("complete.json.tmp")));
            assertTrue(Files.exists(spool.resolve("partial.json.tmp")));
        } finally { service.stop(); }
    }

    @Test
    void shutdownDrainsAcceptedWorkAndLateEventsStillGetPersisted() throws Exception {
        RestTemplate rest = mock(RestTemplate.class);
        AtomicInteger count = new AtomicInteger();
        when(rest.postForEntity(anyString(), any(HttpEntity.class), eq(String.class))).thenAnswer(i -> {
            count.incrementAndGet(); return ResponseEntity.ok("accepted");
        });
        EventDeliveryService service = service(rest, 10);
        service.publish(event("before-stop"));
        service.stop();
        assertEquals(1, count.get());
        assertEquals(0, readyCount());
        service.publish(event("during-stop"));
        assertEquals(1, readyCount());
    }

    private long readyCount() {
        try (var paths = Files.list(spool)) { return paths.filter(p -> p.toString().endsWith(".json")).count(); }
        catch (Exception ex) { throw new AssertionError(ex); }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(condition.getAsBoolean(), "Condition was not reached before deadline");
    }
}
