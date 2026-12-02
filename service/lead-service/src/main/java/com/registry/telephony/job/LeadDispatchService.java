package com.registry.telephony.job;

import com.registry.telephony.handlers.SubmissionStore;
import com.registry.telephony.handlers.SubmissionStore.DispatchClaim;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class LeadDispatchService {
  private final SubmissionStore store;
  private final CentralLeadClient central;
  private final DispatchLeaseService leases;

  @Async
  public void dispatchAsync(UUID id) {
    dispatchNow(id);
  }

  public void dispatchNow(UUID id) {
    DispatchClaim claim = store.claim(id, false, null, null);
    if (claim == null || claim.alreadySent()) return;
    if (!central.configured()) {
      store.noDestination(claim);
      return;
    }
    try (var ignored = leases.maintain(claim)) {
      String response = central.postJson(claim.payload(), claim.leadId());
      store.complete(claim, response);
    } catch (Exception ex) {
      store.fail(claim, ex.getMessage(), false);
      log.warn("Central lead dispatch failed for {}: {}", id, ex.getClass().getSimpleName());
    }
  }
}
