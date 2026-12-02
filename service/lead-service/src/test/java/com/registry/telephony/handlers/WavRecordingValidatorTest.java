package com.registry.telephony.handlers;

import static org.junit.jupiter.api.Assertions.*;

import com.registry.telephony.api.CallEventRequest.RecordingMetadata;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

public class WavRecordingValidatorTest {
  @Test
  void validatesRealWavAndMetadataWithoutClassifyingSpeech() throws Exception {
    byte[] audio = wav(16000);
    var metadata = metadata(audio.length, 1.0);
    String digest =
        new WavRecordingValidator()
            .validate(new MockMultipartFile("recording", "x.wav", "audio/wav", audio), metadata);
    assertEquals(64, digest.length());
  }

  @Test
  void rejectsCorruptAudioAndLyingMetadata() {
    var validator = new WavRecordingValidator();
    byte[] audio = wav(16000);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            validator.validate(
                new MockMultipartFile("recording", "x.wav", "audio/wav", audio),
                metadata(audio.length + 1, 1.0)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            validator.validate(
                new MockMultipartFile("recording", "x.wav", "audio/wav", audio),
                metadata(audio.length, 99.0)));
    audio[0] = 'X';
    assertThrows(
        IllegalArgumentException.class,
        () ->
            validator.validate(
                new MockMultipartFile("recording", "x.wav", "audio/wav", audio),
                metadata(audio.length, 1.0)));
  }

  @Test
  void rejectsUnfinalizedHeadersAndTrailingPartialChunks() {
    byte[] audio = wav(16000);
    ByteBuffer.wrap(audio, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(36);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new WavRecordingValidator()
                .validate(
                    new MockMultipartFile("recording", "x.wav", "audio/wav", audio),
                    metadata(audio.length, 1.0)));
    byte[] trailing = java.util.Arrays.copyOf(wav(16000), 16047);
    ByteBuffer.wrap(trailing, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(trailing.length - 8);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new WavRecordingValidator()
                .validate(
                    new MockMultipartFile("recording", "x.wav", "audio/wav", trailing),
                    metadata(trailing.length, 1.0)));
  }

  public static RecordingMetadata metadata(long bytes, double seconds) {
    var m = new RecordingMetadata();
    m.setSizeBytes(bytes);
    m.setDurationSeconds(seconds);
    m.setContentType("audio/wav");
    return m;
  }

  public static byte[] wav(int dataSize) {
    ByteBuffer b = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN);
    b.put(new byte[] {'R', 'I', 'F', 'F'})
        .putInt(36 + dataSize)
        .put(new byte[] {'W', 'A', 'V', 'E'})
        .put(new byte[] {'f', 'm', 't', ' '})
        .putInt(16)
        .putShort((short) 1)
        .putShort((short) 1)
        .putInt(8000)
        .putInt(16000)
        .putShort((short) 2)
        .putShort((short) 16)
        .put(new byte[] {'d', 'a', 't', 'a'})
        .putInt(dataSize);
    return b.array();
  }
}
