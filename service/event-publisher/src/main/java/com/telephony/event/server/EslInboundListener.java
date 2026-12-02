package com.telephony.event.server;

import jakarta.annotation.PreDestroy;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class EslInboundListener {
    private final String host;
    private final int port;
    private final String password;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final CallEventMapper mapper;
    private final EventDeliveryService delivery;
    private InboundEslConnection connection;
    private boolean stopped;

    public EslInboundListener(@Value("${telephony.esl.host:127.0.0.1}") String host,
            @Value("${telephony.esl.port:8021}") int port,
            @Value("${telephony.esl.password:}") String password,
            @Value("${telephony.esl.connect-timeout-seconds:10}") int connectTimeoutSeconds,
            @Value("${telephony.esl.read-timeout-seconds:45}") int readTimeoutSeconds,
            CallEventMapper mapper, EventDeliveryService delivery) {
        this.host = host;
        this.port = port;
        this.password = password;
        this.connectTimeoutMs = Math.toIntExact(Math.max(1L, connectTimeoutSeconds) * 1000);
        this.readTimeoutMs = Math.toIntExact(Math.max(1L, readTimeoutSeconds) * 1000);
        this.mapper = mapper;
        this.delivery = delivery;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() { ensureConnected(); }

    @Scheduled(fixedDelayString = "${telephony.esl.reconnect-interval-ms:10000}")
    public synchronized void ensureConnected() {
        if (stopped) return;
        if (password == null || password.isBlank()) {
            log.error("FREESWITCH_ESL_PASSWORD is required; call observation is disconnected");
            return;
        }
        if (connection != null && !connection.needsReplacement()) return;
        if (connection != null) connection.close();
        // Each retry has an independent socket/thread. Even a stuck DNS resolver
        // from an old attempt cannot prevent a later reconnect from starting.
        connection = new InboundEslConnection(host, port, password, connectTimeoutMs,
                readTimeoutMs, this::acceptEvent);
        connection.start();
    }

    void acceptEvent(Map<String, String> headers) {
        Map<String, Object> event = mapper.map(headers);
        if (event != null) delivery.publish(event);
    }

    @PreDestroy
    public synchronized void stop() {
        stopped = true;
        if (connection != null) connection.close();
    }
}
