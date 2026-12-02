package com.registry.telephony.job;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.registry.telephony.handlers.SubmissionStore;
import com.registry.telephony.handlers.SubmissionStore.DispatchClaim;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LeadDispatchServiceTest {
  private final SubmissionStore store = mock(SubmissionStore.class);
  private final CentralLeadClient central = mock(CentralLeadClient.class);
  private final LeadDispatchService service =
      new LeadDispatchService(store, central, mock(DispatchLeaseService.class));

  @Test
  void concurrentOrRecordingWorkIsNotDispatchedAsJson() {
    UUID id = UUID.randomUUID();
    when(store.claim(id, false, null, null)).thenReturn(null);
    service.dispatchNow(id);
    verifyNoInteractions(central);
  }

  @Test
  void successfulDispatchCommitsReceipt() {
    var claim = claim();
    when(store.claim(claim.id(), false, null, null)).thenReturn(claim);
    when(central.configured()).thenReturn(true);
    when(central.postJson(claim.payload(), claim.leadId())).thenReturn("accepted");
    service.dispatchNow(claim.id());
    verify(store).complete(claim, "accepted");
  }

  @Test
  void failedDispatchIsRetainedForRetry() {
    var claim = claim();
    when(store.claim(claim.id(), false, null, null)).thenReturn(claim);
    when(central.configured()).thenReturn(true);
    when(central.postJson(claim.payload(), claim.leadId()))
        .thenThrow(new IllegalStateException("timeout"));
    service.dispatchNow(claim.id());
    verify(store).fail(claim, "timeout", false);
  }

  private DispatchClaim claim() {
    return new DispatchClaim(
        UUID.randomUUID(),
        UUID.randomUUID(),
        new ObjectMapper().createObjectNode(),
        "call-1",
        false);
  }
}
