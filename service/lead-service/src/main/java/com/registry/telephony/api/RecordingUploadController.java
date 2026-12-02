package com.registry.telephony.api;

import com.registry.telephony.handlers.RecordingSubmissionService;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/recordings")
@RequiredArgsConstructor
public class RecordingUploadController {
  private final RecordingSubmissionService recordings;

  @PutMapping(value = "/{recordingId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<Map<String, String>> upload(
      @PathVariable UUID recordingId,
      @RequestPart("metadata") CallEventRequest metadata,
      @RequestPart("recording") MultipartFile recording) {
    return ResponseEntity.ok(recordings.submit(recordingId, metadata, recording));
  }
}
