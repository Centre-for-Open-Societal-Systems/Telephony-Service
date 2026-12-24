package com.telephony.event.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

/** Every accepted event is on disk before it enters the bounded HTTP work queue. */
@Service
@Slf4j
public class EventDeliveryService {
    private final RestTemplate rest;
    private final ObjectMapper mapper;
    private final String url;
    private final int maxAttempts;
    private final long retryDelayMs;
    private final Path spool;
    private final ThreadPoolExecutor workers;
    private final Set<Path> inFlight = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean accepting = new AtomicBoolean(true);

    public EventDeliveryService(@Qualifier("restTemplate") RestTemplate rest, ObjectMapper mapper,
            @Value("${telephony.lead-service.url:http://lead-service:8080}") String baseUrl,
            @Value("${telephony.lead-service.max-retries:3}") int maxAttempts,
            @Value("${telephony.lead-service.retry-delay-ms:1000}") long retryDelayMs,
            @Value("${telephony.esl.spool-dir:spool}") String spoolDir,
            @Value("${telephony.lead-service.dispatch-queue-capacity:100}") int queueCapacity) throws IOException {
        this.rest = rest;
        this.mapper = mapper;
        this.url = baseUrl.replaceAll("/+$", "") + "/api/v1/call-events";
        this.maxAttempts = Math.max(1, maxAttempts);
        this.retryDelayMs = Math.max(0, retryDelayMs);
        this.spool = Path.of(spoolDir).toAbsolutePath();
        Files.createDirectories(spool);
        recoverTemporaryFiles();
        this.workers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queueCapacity)), runnable -> {
                    Thread thread = new Thread(runnable, "call-event-delivery");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    public void publish(Map<String, Object> event) {
        if (!accepting.get()) {
            // Still persist an event racing shutdown; a later process will deliver it.
            log.warn("Persisting event received during publisher shutdown");
        }
        try {
            Path ready = spool.resolve("event-" + UUID.randomUUID() + ".json");
            Path temporary = ready.resolveSibling(ready.getFileName() + ".tmp");
            byte[] bytes = mapper.writeValueAsBytes(event);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            moveReady(temporary, ready);
            log.info("Call event persisted callId={} eventType={} serviceId={} submissionType={}",
                    event.get("uniqueId"), event.get("eventType"), event.get("serviceId"), event.get("submissionType"));
            if (accepting.get()) submit(ready);
        } catch (IOException ex) {
            // This is a genuine capture failure: don't hide it behind a successful HTTP log.
            log.error("Could not durably spool call event {}; check spool storage", event.get("uniqueId"), ex);
            throw new IllegalStateException("Could not durably spool call event", ex);
        }
    }

    @Scheduled(fixedDelayString = "${telephony.esl.spool-retry-interval-ms:30000}")
    public void retrySpooledEvents() {
        if (!accepting.get()) return;
        try (Stream<Path> files = Files.list(spool)) {
            files.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .filter(Files::isRegularFile).forEach(this::submit);
        } catch (IOException ex) {
            log.error("Could not scan event spool", ex);
        }
    }

    private void submit(Path path) {
        if (!inFlight.add(path)) return;
        try {
            workers.execute(() -> {
                try { deliver(path); }
                finally { inFlight.remove(path); }
            });
        } catch (RejectedExecutionException ex) {
            inFlight.remove(path);
            // Disk is the overflow queue; the scheduled scan will try again.
            log.debug("Delivery queue full or stopping; retaining {}", path.getFileName());
        }
    }

    private void deliver(Path path) {
        String json;
        JsonNode node;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
            node = mapper.readTree(json);
            if (node == null || !node.isObject() || !node.hasNonNull("eventType") || !node.hasNonNull("uniqueId")) {
                throw new IOException("Spool entry is not a call event object");
            }
        } catch (IOException ex) {
            log.error("Unreadable/malformed event spool entry {}; retaining for repair", path.getFileName(), ex);
            return;
        }
        String callId = node.path("uniqueId").asText();
        String eventType = node.path("eventType").asText();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (Thread.currentThread().isInterrupted()) return;
            log.info("Delivering call event callId={} eventType={} attempt={}/{}",
                    callId, eventType, attempt, maxAttempts);
            try {
                var response = rest.postForEntity(url, new HttpEntity<>(json, headers), String.class);
                if (!response.getStatusCode().is2xxSuccessful()) throw new IOException("Unexpected call-event response " + response.getStatusCode());
                if (Files.deleteIfExists(path)) forceDirectory(spool);
                log.info("Call event delivered callId={} eventType={} httpStatus={}",
                        callId, eventType, response.getStatusCode().value());
                return;
            } catch (Exception ex) {
                Integer status = ex instanceof RestClientResponseException responseError
                        ? responseError.getStatusCode().value() : null;
                log.warn("Call-event delivery failed callId={} eventType={} attempt={}/{} spool={} httpStatus={} errorType={}",
                        callId, eventType, attempt, maxAttempts, path.getFileName(), status,
                        ex.getClass().getSimpleName());
                if (attempt < maxAttempts && retryDelayMs > 0) {
                    try { Thread.sleep(retryDelayMs); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
                }
            }
        }
    }

    private void recoverTemporaryFiles() throws IOException {
        try (Stream<Path> files = Files.list(spool)) {
            for (Path path : files.filter(p -> p.getFileName().toString().endsWith(".json.tmp")).toList()) {
                try {
                    JsonNode node = mapper.readTree(Files.readString(path));
                    if (node == null || !node.isObject() || !node.hasNonNull("eventType") || !node.hasNonNull("uniqueId")) {
                        throw new IOException("Incomplete spool entry");
                    }
                    String name = path.getFileName().toString();
                    moveReady(path, path.resolveSibling(name.substring(0, name.length() - 4)));
                } catch (IOException ex) {
                    log.error("Incomplete temporary spool entry {}; retaining for repair", path.getFileName());
                }
            }
        }
    }

    private static void moveReady(Path source, Path destination) throws IOException {
        try { Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException ex) { Files.move(source, destination); }
        // Forcing the file protects its bytes, but the rename itself lives in the
        // directory. Sync both before treating the event as durably accepted.
        forceDirectory(destination.getParent());
    }

    private static void forceDirectory(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (UnsupportedOperationException ex) {
            throw new IOException("Event spool filesystem does not support directory fsync", ex);
        }
    }

    @PreDestroy
    public void stop() {
        accepting.set(false);
        workers.shutdown();
        try {
            if (!workers.awaitTermination(30, TimeUnit.SECONDS)) workers.shutdownNow();
        } catch (InterruptedException ex) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
