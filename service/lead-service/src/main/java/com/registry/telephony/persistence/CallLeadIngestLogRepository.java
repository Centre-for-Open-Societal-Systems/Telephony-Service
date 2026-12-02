package com.registry.telephony.persistence;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CallLeadIngestLogRepository extends JpaRepository<CallLeadIngestLog, UUID> {

  boolean existsByIdempotencyKey(String idempotencyKey);

  Optional<CallLeadIngestLog> findByIdempotencyKey(String idempotencyKey);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT l FROM CallLeadIngestLog l WHERE l.idempotencyKey = :key")
  Optional<CallLeadIngestLog> lockByKey(@Param("key") String key);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT l FROM CallLeadIngestLog l WHERE l.id = :id")
  Optional<CallLeadIngestLog> lockById(@Param("id") UUID id);

  @Query(
      """
      SELECT l FROM CallLeadIngestLog l
      WHERE l.processingStatus IN :statuses
      AND (l.nextRetryAt IS NULL OR l.nextRetryAt <= :now)
      AND l.updatedAt < :cutoff
      """)
  List<CallLeadIngestLog> findStale(
      @Param("statuses") List<CallLeadProcessingStatus> statuses,
      @Param("now") Instant now,
      @Param("cutoff") Instant cutoff);
}
