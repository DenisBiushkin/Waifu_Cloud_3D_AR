package com.bdv_waifu.waifu_cloud.repository;

import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Queue primitives are portable native SQL (H2 for tests, PostgreSQL in production).
 * Timestamps are passed as parameters from Java; no FOR UPDATE SKIP LOCKED / RETURNING.
 */
public interface GenerationJobRepository extends JpaRepository<GenerationJobEntity, UUID> {
	Optional<GenerationJobEntity> findByLeaseToken(UUID leaseToken);
	Optional<GenerationJobEntity> findFirstByFigureIdOrderByCreatedAtDesc(UUID figureId);
	List<GenerationJobEntity> findAllByFigureIdIn(Collection<UUID> figureIds);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query(value = """
		UPDATE waifu_cloud.generation_jobs
		SET status = 'RUNNING', lease_token = :leaseToken, lease_expires_at = :leaseExpiresAt,
		    heartbeat_at = CURRENT_TIMESTAMP, attempt = attempt + 1
		WHERE id = (SELECT id FROM waifu_cloud.generation_jobs
		            WHERE status = 'QUEUED' AND attempt < max_attempts
		            ORDER BY created_at FETCH FIRST 1 ROW ONLY)""", nativeQuery = true)
	int claim(@Param("leaseToken") UUID leaseToken, @Param("leaseExpiresAt") Instant leaseExpiresAt);

	@Modifying(clearAutomatically = true)
	@Query(value = """
		UPDATE waifu_cloud.generation_jobs
		SET heartbeat_at = CURRENT_TIMESTAMP, lease_expires_at = :leaseExpiresAt
		WHERE id = :jobId AND lease_token = :leaseToken AND status = 'RUNNING'""", nativeQuery = true)
	int heartbeat(@Param("jobId") UUID jobId, @Param("leaseToken") UUID leaseToken,
		@Param("leaseExpiresAt") Instant leaseExpiresAt);

	@Modifying(clearAutomatically = true)
	@Query(value = """
		UPDATE waifu_cloud.generation_jobs
		SET status = 'QUEUED', lease_token = NULL, lease_expires_at = NULL, heartbeat_at = NULL
		WHERE status = 'RUNNING' AND lease_expires_at < CURRENT_TIMESTAMP AND attempt < max_attempts""",
		nativeQuery = true)
	int requeueExpired();

	@Modifying(clearAutomatically = true)
	@Query(value = """
		UPDATE waifu_cloud.generation_jobs
		SET status = 'FAILED', lease_token = NULL, lease_expires_at = NULL,
		    error_message = 'retries exhausted (lease lost)'
		WHERE status = 'RUNNING' AND lease_expires_at < CURRENT_TIMESTAMP AND attempt >= max_attempts""",
		nativeQuery = true)
	int failExhausted();
}
