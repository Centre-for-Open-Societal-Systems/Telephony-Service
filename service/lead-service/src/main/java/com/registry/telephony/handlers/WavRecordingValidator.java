package com.registry.telephony.handlers;

import com.registry.telephony.api.CallEventRequest.RecordingMetadata;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/** Validate and hash with fixed memory; audio is never loaded into a byte array. */
@Component
public class WavRecordingValidator {
  public String validate(MultipartFile file, RecordingMetadata metadata) throws IOException {
    if (metadata == null
        || metadata.getSizeBytes() == null
        || metadata.getSizeBytes() != file.getSize()
        || metadata.getContentType() == null
        || !"audio/wav".equalsIgnoreCase(metadata.getContentType())
        || !"audio/wav".equalsIgnoreCase(file.getContentType()))
      throw new IllegalArgumentException("Recording size/content type mismatch");
    if (metadata.getDurationSeconds() == null
        || !Double.isFinite(metadata.getDurationSeconds())
        || metadata.getDurationSeconds() < 0)
      throw new IllegalArgumentException("A valid recording duration is required");
    try (InputStream input = file.getInputStream()) {
      byte[] header = input.readNBytes(12);
      if (header.length != 12 || !ascii(header, 0, "RIFF") || !ascii(header, 8, "WAVE"))
        throw new IllegalArgumentException("Recording must be a RIFF/WAVE file");
      long declaredSize =
          Integer.toUnsignedLong(
                  ByteBuffer.wrap(header, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt())
              + 8;
      if (declaredSize != file.getSize())
        throw new IllegalArgumentException("WAV recording is not finalized or has trailing data");
      long position = 12, audioBytes = -1;
      int byteRate = 0;
      boolean pcm = false;
      while (position + 8 <= file.getSize()) {
        byte[] chunk = input.readNBytes(8);
        if (chunk.length != 8) throw new IllegalArgumentException("Truncated WAV chunk");
        long length =
            Integer.toUnsignedLong(
                ByteBuffer.wrap(chunk, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
        position += 8;
        if (position + length > file.getSize())
          throw new IllegalArgumentException("Truncated WAV data");
        if (ascii(chunk, 0, "fmt ")) {
          if (length < 16) throw new IllegalArgumentException("Invalid WAV format");
          byte[] format = input.readNBytes(16);
          ByteBuffer fmt = ByteBuffer.wrap(format).order(ByteOrder.LITTLE_ENDIAN);
          int encoding = Short.toUnsignedInt(fmt.getShort()),
              channels = Short.toUnsignedInt(fmt.getShort());
          int rate = fmt.getInt();
          byteRate = fmt.getInt();
          int alignment = Short.toUnsignedInt(fmt.getShort()),
              bits = Short.toUnsignedInt(fmt.getShort());
          pcm =
              encoding == 1
                  && channels == 1
                  && bits == 16
                  && rate == 8000
                  && byteRate == 16000
                  && alignment == 2;
          input.skipNBytes(length - 16);
        } else {
          if (ascii(chunk, 0, "data")) audioBytes = length;
          input.skipNBytes(length);
        }
        position += length;
        if ((length & 1) != 0) {
          input.skipNBytes(1);
          position++;
        }
      }
      if (position != file.getSize())
        throw new IllegalArgumentException("Truncated WAV chunk header");
      if (!pcm || audioBytes <= 0 || audioBytes % 2 != 0)
        throw new IllegalArgumentException("Expected nonempty mono 8 kHz 16-bit PCM WAV audio");
      double duration = (double) audioBytes / byteRate;
      if (Math.abs(metadata.getDurationSeconds() - duration) > 0.25)
        throw new IllegalArgumentException("Recording duration does not match WAV data");
    }
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      try (InputStream input = new DigestInputStream(file.getInputStream(), digest)) {
        input.transferTo(OutputStream.nullOutputStream());
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (java.security.NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }

  private static boolean ascii(byte[] bytes, int offset, String expected) {
    for (int i = 0; i < expected.length(); i++)
      if (bytes[offset + i] != (byte) expected.charAt(i)) return false;
    return true;
  }
}
