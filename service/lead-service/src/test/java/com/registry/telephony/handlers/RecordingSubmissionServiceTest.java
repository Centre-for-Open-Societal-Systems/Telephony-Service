package com.registry.telephony.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.registry.telephony.api.CallEventRequest;
import com.registry.telephony.features.RecordingDelivery;
import com.registry.telephony.job.DispatchLeaseService;
import com.registry.telephony.persistence.CallLeadIngestLog;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class RecordingSubmissionServiceTest {
  @Test
  void recordingDeliveryIsSelectedByServiceId() throws Exception {
    var grievance = mock(RecordingDelivery.class);
    when(grievance.serviceId()).thenReturn("access-to-grievance");
    var other = mock(RecordingDelivery.class);
    when(other.serviceId()).thenReturn("test-recording-service");
    when(other.configured()).thenReturn(true);

    var classifier = mock(SubmissionClassifier.class);
    var audit = mock(CallAuditService.class);
    var intake = mock(SubmissionIntakeService.class);
    var payloads = mock(SubmissionPayloadFactory.class);
    var store = mock(SubmissionStore.class);
    var wav = mock(WavRecordingValidator.class);
    var leases = mock(DispatchLeaseService.class);
    var service = new RecordingSubmissionService(
        classifier, audit, intake, payloads, store, List.of(grievance, other), wav, leases);

    UUID callId = UUID.randomUUID();
    var metadata = new CallEventRequest();
    metadata.setSchemaVersion(2);
    metadata.setServiceId(other.serviceId());
    metadata.setUniqueId(callId.toString());
    metadata.setRecordingId(callId.toString());
    metadata.setVoiceStatus("NO_SPEECH");
    metadata.setFinishReason("SILENCE_TIMEOUT");
    metadata.setCaptureStatus("COMPLETE");
    metadata.setRecording(WavRecordingValidatorTest.metadata(16044, 1.0));
    var audio = new MockMultipartFile("recording", WavRecordingValidatorTest.wav(16000));
    when(wav.validate(audio, metadata.getRecording())).thenReturn("recording-digest");

    var row = new CallLeadIngestLog();
    row.setId(UUID.randomUUID());
    when(intake.receive(metadata, true)).thenReturn(row);
    var payload = new ObjectMapper().createObjectNode();
    when(payloads.create(metadata)).thenReturn(payload);
    var prepared = mock(RecordingDelivery.PreparedRecording.class);
    when(other.prepare(payload)).thenReturn(prepared);
    var claim = new SubmissionStore.DispatchClaim(
        row.getId(), UUID.randomUUID(), payload, callId.toString(), false);
    when(store.claim(row.getId(), true, "recording-digest", payload)).thenReturn(claim);
    when(leases.maintain(claim)).thenReturn(() -> {});
    when(prepared.post(audio, callId.toString())).thenReturn("stored-audio-receipt");

    assertEquals(
        Map.of("status", "submitted", "recordingId", callId.toString()),
        service.submit(callId, metadata, audio));
    verify(other).validateSize(audio.getSize());
    verify(store).complete(claim, "stored-audio-receipt");
    verify(grievance).serviceId();
    verifyNoMoreInteractions(grievance);
  }
}
