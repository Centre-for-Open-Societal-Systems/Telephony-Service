package com.registry.telephony.api;

import com.registry.telephony.handlers.CallAuditService;
import com.registry.telephony.handlers.SubmissionClassifier;
import com.registry.telephony.handlers.SubmissionIntakeService;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/call-events")
@RequiredArgsConstructor
public class CallEventController {
  private final CallAuditService audit;
  private final SubmissionClassifier classifier;
  private final SubmissionIntakeService intake;

  @PostMapping
  public ResponseEntity<Map<String, String>> receiveCallEvent(@RequestBody CallEventRequest event) {
    if (event.getEventType() == null
        || !Set.of("CALL_START", "CALL_ANSWER", "CALL_HANGUP").contains(event.getEventType()))
      throw new IllegalArgumentException("Unsupported eventType");
    classifier.normalize(event);
    var logged = audit.save(event);
    // An ingest failure must return non-2xx, so the publisher retries rather than losing the
    // submission.
    if ("CALL_HANGUP".equals(event.getEventType())) intake.receive(event, false);
    return ResponseEntity.ok(
        Map.of(
            "status",
            logged.isActionable() ? "accepted" : "audit_only",
            "eventId",
            logged.getId().toString()));
  }
}
