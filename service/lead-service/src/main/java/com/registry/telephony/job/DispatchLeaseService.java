package com.registry.telephony.job;

import com.registry.telephony.handlers.SubmissionStore;
import com.registry.telephony.handlers.SubmissionStore.DispatchClaim;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Renew database ownership while a large HTTP upload is in flight. */
@Component
@RequiredArgsConstructor
@Slf4j
public class DispatchLeaseService {
  private final SubmissionStore store;
  private final ScheduledExecutorService timer =
      Executors.newSingleThreadScheduledExecutor(
          r -> {
            Thread t = new Thread(r, "lead-dispatch-lease");
            t.setDaemon(true);
            return t;
          });

  public Lease maintain(DispatchClaim claim) {
    var future =
        timer.scheduleWithFixedDelay(
            () -> {
              try {
                if (!store.renew(claim)) log.warn("Dispatch ownership changed for {}", claim.id());
              } catch (Exception ex) {
                log.warn(
                    "Could not renew dispatch lease for {}: {}",
                    claim.id(),
                    ex.getClass().getSimpleName());
              }
            },
            20,
            20,
            TimeUnit.SECONDS);
    return () -> future.cancel(false);
  }

  @PreDestroy
  public void stop() {
    timer.shutdownNow();
  }

  public interface Lease extends AutoCloseable {
    @Override
    void close();
  }
}
