package com.telephony.event.server;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** The small subset of ESL framing needed by the inbound event observer. */
record EslFrame(Map<String, String> headers, byte[] body) {
    private static final int MAX_HEADER_BYTES = 64 * 1024;
    private static final int MAX_EVENT_BYTES = 8 * 1024 * 1024;

    static EslFrame read(InputStream input) throws IOException {
        ByteArrayOutputStream block = new ByteArrayOutputStream();
        int lineLength = 0;
        while (true) {
            int b = input.read();
            if (b < 0) throw new EOFException("FreeSWITCH closed the event socket");
            if (block.size() >= MAX_HEADER_BYTES) throw new IOException("ESL header block too large");
            block.write(b);
            if (b == '\n') {
                if (lineLength == 0) break;
                lineLength = 0;
            } else if (b != '\r') {
                lineLength++;
            }
        }
        Map<String, String> headers = parseHeaders(block.toString(StandardCharsets.UTF_8), true);
        int length = 0;
        String rawLength = headers.get("content-length");
        if (rawLength != null) {
            try { length = Integer.parseInt(rawLength); }
            catch (NumberFormatException ex) { throw new IOException("Invalid ESL Content-Length", ex); }
        }
        if (length < 0 || length > MAX_EVENT_BYTES) throw new IOException("Invalid ESL event body length");
        byte[] body = input.readNBytes(length);
        if (body.length != length) throw new EOFException("Truncated ESL event body");
        return new EslFrame(headers, body);
    }

    Map<String, String> eventHeaders() throws IOException {
        return parseHeaders(new String(body, StandardCharsets.UTF_8), false);
    }

    private static Map<String, String> parseHeaders(String source, boolean lowerCase) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String line : source.split("\n")) {
            if (line.isBlank()) break;
            int separator = line.indexOf(':');
            if (separator < 1) throw new IOException("Malformed ESL header");
            String name = line.substring(0, separator).trim();
            if (lowerCase) name = name.toLowerCase(Locale.ROOT);
            String value = line.substring(separator + 1).trim();
            if (!lowerCase) {
                try { value = URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8); }
                catch (IllegalArgumentException ignored) { /* Preserve malformed raw values. */ }
            }
            // Repeated framing lengths are ambiguous; never consume an uncertain body.
            if (lowerCase && "content-length".equals(name) && headers.containsKey(name)) {
                throw new IOException("Duplicate ESL Content-Length");
            }
            headers.putIfAbsent(name, value);
        }
        return headers;
    }
}
