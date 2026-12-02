package com.telephony.event.server;

import static org.junit.jupiter.api.Assertions.*;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class EslFrameTest {
    @Test
    void readsFragmentedUtf8BodyByByteLengthAndKeepsNextFrameAligned() throws Exception {
        String body = "Event-Name: CHANNEL_HANGUP_COMPLETE\nCaller-Caller-ID-Number: %2B251911111111\nvariable_service_data: %7B%22text%22%3A%22%E1%88%B0%E1%88%8B%E1%88%9D%22%7D\nUnknown: literal+plus\n\n";
        byte[] wire = ("Content-Type: text/event-plain\nContent-Length: " + body.getBytes(StandardCharsets.UTF_8).length
                + "\n\n" + body + "Content-Type: command/reply\nReply-Text: +OK\n\n").getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream stream = new ByteArrayInputStream(wire) {
            @Override public synchronized int read(byte[] b, int off, int len) { return super.read(b, off, Math.min(len, 3)); }
        };
        EslFrame frame = EslFrame.read(stream);
        assertEquals("+251911111111", frame.eventHeaders().get("Caller-Caller-ID-Number"));
        assertEquals("{\"text\":\"ሰላም\"}", frame.eventHeaders().get("variable_service_data"));
        assertEquals("literal+plus", frame.eventHeaders().get("Unknown"));
        assertEquals("+OK", EslFrame.read(stream).headers().get("reply-text"));
    }

    @Test
    void rejectsTruncationAndAmbiguousFraming() {
        assertThrows(EOFException.class, () -> read("Content-Length: 4\n\nx"));
        assertThrows(IOException.class, () -> read("Content-Length: 1\nContent-Length: 2\n\nxx"));
        assertThrows(IOException.class, () -> read("Content-Length: -1\n\n"));
        assertThrows(IOException.class, () -> read("Content-Length: nope\n\n"));
        assertThrows(IOException.class, () -> read("Malformed\n\n"));
    }

    private EslFrame read(String source) throws Exception {
        return EslFrame.read(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)));
    }
}
