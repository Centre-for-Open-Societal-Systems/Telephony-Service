package com.telephony.event.server;

import static org.junit.jupiter.api.Assertions.*;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class InboundEslConnectionTest {
    @Test
    void authenticatesSubscribesAndReconnectsWithIndependentSocket() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            AtomicInteger subscriptions = new AtomicInteger();
            AtomicInteger events = new AtomicInteger();
            CountDownLatch secondEvent = new CountDownLatch(2);
            Thread peer = peer(failure, () -> {
                for (int i = 0; i < 2; i++) {
                    try (Socket socket = server.accept()) {
                        handshake(socket, subscriptions);
                        event(socket, "Event-Name: CHANNEL_HANGUP_COMPLETE\nUnique-ID: " + i + "\n\n");
                    }
                }
            });
            InboundEslConnection first = new InboundEslConnection("127.0.0.1", server.getLocalPort(), "secret", 1000, 1000,
                    h -> { events.incrementAndGet(); secondEvent.countDown(); });
            first.start();
            await(first::needsReplacement);
            InboundEslConnection second = new InboundEslConnection("127.0.0.1", server.getLocalPort(), "secret", 1000, 1000,
                    h -> { events.incrementAndGet(); secondEvent.countDown(); });
            second.start();
            assertTrue(secondEvent.await(3, TimeUnit.SECONDS));
            first.close(); second.close(); peer.join(1000);
            assertNull(failure.get());
            assertEquals(2, events.get());
            assertEquals(2, subscriptions.get());
        }
    }

    @Test
    void unresponsiveAuthenticationCannotBlockReplacement() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CountDownLatch connected = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread peer = peer(failure, () -> {
                try (Socket ignored = server.accept()) {
                    connected.countDown(); release.await(3, TimeUnit.SECONDS);
                }
            });
            InboundEslConnection connection = new InboundEslConnection("127.0.0.1", server.getLocalPort(), "secret", 80, 1000, h -> fail());
            connection.start();
            assertTrue(connected.await(1, TimeUnit.SECONDS));
            await(connection::needsReplacement);
            assertFalse(connection.isReady());
            assertTimeoutPreemptively(Duration.ofMillis(200), connection::close);
            release.countDown(); peer.join(1000);
        }
    }

    @Test
    void staleHeartbeatAndTruncatedFramesCloseTheConnection() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread peer = peer(failure, () -> {
                try (Socket socket = server.accept()) {
                    handshake(socket, new AtomicInteger());
                    write(socket, "Content-Type: text/event-plain\nContent-Length: 100\n\npartial");
                    release.await(3, TimeUnit.SECONDS);
                }
            });
            AtomicInteger events = new AtomicInteger();
            InboundEslConnection connection = new InboundEslConnection("127.0.0.1", server.getLocalPort(), "secret", 1000, 80, h -> events.incrementAndGet());
            connection.start();
            // The watchdog can detect staleness before the reader closes the
            // socket. Wait for both outcomes before checking event delivery.
            await(() -> connection.needsReplacement() && !connection.isReady());
            assertEquals(0, events.get());
            connection.close(); release.countDown(); peer.join(1000);
            assertNull(failure.get());
        }
    }

    @Test
    void watchdogDoesNotCreateDuplicateSubscriptionsWhileConnectionIsHealthy() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            CountDownLatch connected = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger subscriptions = new AtomicInteger();
            Thread peer = peer(failure, () -> {
                try (Socket socket = server.accept()) {
                    handshake(socket, subscriptions);
                    connected.countDown(); release.await(3, TimeUnit.SECONDS);
                }
            });
            var mapper = new CallEventMapper(new com.fasterxml.jackson.databind.ObjectMapper(), "public");
            EslInboundListener listener = new EslInboundListener("127.0.0.1", server.getLocalPort(), "secret", 1, 5,
                    mapper, org.mockito.Mockito.mock(EventDeliveryService.class));
            listener.ensureConnected();
            assertTrue(connected.await(1, TimeUnit.SECONDS));
            for (int i = 0; i < 10; i++) listener.ensureConnected();
            assertEquals(1, subscriptions.get());
            listener.stop(); release.countDown(); peer.join(1000);
            assertNull(failure.get());
        }
    }

    private static void handshake(Socket socket, AtomicInteger subscriptions) throws Exception {
        socket.setSoTimeout(2000);
        BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
        write(socket, "Content-Type: auth/request\n\n");
        assertTrue(command(input).startsWith("auth secret"));
        write(socket, "Content-Type: command/reply\nReply-Text: +OK accepted\n\n");
        assertEquals("event plain " + InboundEslConnection.SUBSCRIPTIONS, command(input));
        subscriptions.incrementAndGet();
        write(socket, "Content-Type: command/reply\nReply-Text: +OK event listener enabled\n\n");
    }

    private static String command(BufferedInputStream input) throws IOException {
        StringBuilder command = new StringBuilder();
        for (int b; (b = input.read()) >= 0;) {
            command.append((char)b);
            if (command.toString().endsWith("\n\n")) return command.toString().trim();
        }
        throw new IOException("No command");
    }

    private static void event(Socket socket, String body) throws IOException {
        write(socket, "Content-Type: text/event-plain\nContent-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\n\n" + body);
    }

    private static void write(Socket socket, String wire) throws IOException {
        socket.getOutputStream().write(wire.getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
    }

    private static Thread peer(AtomicReference<Throwable> failure, ThrowingRunnable runnable) {
        Thread peer = new Thread(() -> { try { runnable.run(); } catch (Throwable ex) { failure.set(ex); } });
        peer.setDaemon(true); peer.start(); return peer;
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), "Condition was not reached before deadline");
    }

    private interface ThrowingRunnable { void run() throws Exception; }
}
