package com.registry.telephony.job;

import com.registry.telephony.handlers.SubmissionStore;
import com.registry.telephony.handlers.SubmissionStore.DispatchClaim;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;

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
    if (claim == null) {
      log.debug("Lead dispatch skipped submissionId={} reason=NOT_ELIGIBLE", id);
      return;
    }
    if (claim.alreadySent()) {
      log.info("Lead already delivered callId={} submissionId={}", claim.leadId(), id);
      return;
    }
    if (!central.configured()) {
      store.noDestination(claim);
      log.warn("Lead dispatch skipped callId={} submissionId={} reason=DESTINATION_NOT_CONFIGURED", claim.leadId(), id);
      return;
    }
    try (var ignored = leases.maintain(claim)) {
      log.info("Sending lead to registry callId={} submissionId={}", claim.leadId(), id);
      String response = central.postJson(claim.payload(), claim.leadId());
      store.complete(claim, response);
      log.info("Lead delivery committed callId={} submissionId={} status=SENT", claim.leadId(), id);
    } catch (Exception ex) {
      store.fail(claim, ex.getMessage(), false);
      Integer status = ex instanceof RestClientResponseException responseError
          ? responseError.getStatusCode().value() : null;
      log.warn("Central lead dispatch failed callId={} submissionId={} httpStatus={} errorType={}",
          claim.leadId(), id, status, ex.getClass().getSimpleName());
    }
  }
}
