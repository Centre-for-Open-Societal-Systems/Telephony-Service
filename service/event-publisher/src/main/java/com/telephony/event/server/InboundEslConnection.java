package com.telephony.event.server;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;

/** Owns one socket and one daemon reader; cancellation closes TCP without an ESL round trip. */
@Slf4j
final class InboundEslConnection implements AutoCloseable {
    static final String SUBSCRIPTIONS = "CHANNEL_CREATE CHANNEL_ANSWER CHANNEL_HANGUP_COMPLETE HEARTBEAT";
    private final String host;
    private final int port;
    private final String password;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final Consumer<Map<String, String>> consumer;
    private final Socket socket = new Socket();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final long createdAt = System.nanoTime();
    private volatile long lastFrameAt = createdAt;
    private volatile boolean ready;
    private volatile Thread reader;

    InboundEslConnection(String host, int port, String password, int connectTimeoutMs,
                         int readTimeoutMs, Consumer<Map<String, String>> consumer) {
        if (password.indexOf('\r') >= 0 || password.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("ESL password cannot contain line breaks");
        }
        this.host = host;
        this.port = port;
        this.password = password;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.consumer = consumer;
    }

    void start() {
        reader = new Thread(this::run, "esl-inbound-reader");
        reader.setDaemon(true);
        reader.start();
    }

    boolean isReady() { return ready && !closed.get(); }
    boolean needsReplacement() {
        if (closed.get()) return true;
        long elapsedMs = (System.nanoTime() - (ready ? lastFrameAt : createdAt)) / 1_000_000;
        // Also bounds a peer that dribbles an incomplete frame indefinitely. The
        // HEARTBEAT subscription makes an otherwise idle healthy connection active.
        return elapsedMs > (ready ? readTimeoutMs : 3L * connectTimeoutMs);
    }

    private void run() {
        try {
            socket.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            if (closed.get()) return;
            socket.setSoTimeout(connectTimeoutMs);
            socket.setTcpNoDelay(true);
            BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
            EslFrame greeting = read(input);
            if (!"auth/request".equals(greeting.headers().get("content-type"))) {
                throw new IOException("FreeSWITCH did not request authentication");
            }
            send("auth " + password);
            requireOk(read(input), "authentication");
            send("event plain " + SUBSCRIPTIONS);
            EslFrame subscription;
            do {
                subscription = read(input);
                if ("text/event-plain".equals(subscription.headers().get("content-type"))) {
                    deliver(subscription);
                }
            } while ("text/event-plain".equals(subscription.headers().get("content-type")));
            requireOk(subscription, "event subscription");
            if (closed.get()) return;
            socket.setSoTimeout(readTimeoutMs);
            ready = true;
            log.info("Connected to FreeSWITCH {}:{}; observing channel events", host, port);
            while (!closed.get()) {
                EslFrame frame = read(input);
                String type = frame.headers().get("content-type");
                if ("text/event-plain".equals(type)) deliver(frame);
                else if ("text/disconnect-notice".equals(type)) break;
            }
        } catch (IOException | RuntimeException ex) {
            if (!closed.get()) log.warn("FreeSWITCH ESL connection {}:{} failed: {}", host, port, ex.getMessage());
        } finally {
            close();
        }
    }

    private EslFrame read(BufferedInputStream input) throws IOException {
        EslFrame frame = EslFrame.read(input);
        lastFrameAt = System.nanoTime();
        return frame;
    }

    private void deliver(EslFrame frame) throws IOException {
        if (closed.get()) return;
        try { consumer.accept(frame.eventHeaders()); }
        catch (RuntimeException ex) { log.error("Failed to process FreeSWITCH event", ex); }
    }

    private void send(String command) throws IOException {
        socket.getOutputStream().write((command + "\n\n").getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
    }

    private static void requireOk(EslFrame frame, String operation) throws IOException {
        if (!"command/reply".equals(frame.headers().get("content-type"))
                || !frame.headers().getOrDefault("reply-text", "").startsWith("+OK")) {
            throw new IOException("FreeSWITCH rejected " + operation);
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            ready = false;
            try { socket.close(); } catch (IOException ignored) { }
            Thread current = reader;
            if (current != null && current != Thread.currentThread()) current.interrupt();
        }
    }
}
