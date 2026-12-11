package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.domain.JobStatus;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.entity.UserEntity;
import com.bdv_waifu.waifu_cloud.repository.FigureRepository;
import com.bdv_waifu.waifu_cloud.repository.GenerationJobRepository;
import com.bdv_waifu.waifu_cloud.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Queue primitives against the same H2 (PostgreSQL mode) schema as the full app:
 * portable SQL is exercised exactly as it runs in tests, transactional and rolled back.
 * The project has no spring-boot-test-autoconfigure dependency, so the existing
 * full-context style (like UserIdentityTests) is used instead of @DataJpaTest.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class GenerationJobRepositoryTests {
	@Autowired GenerationJobRepository jobs;
	@Autowired FigureRepository figures;
	@Autowired UserRepository users;

	@BeforeEach
	void clearQueue() {
		// Other Spring tests may leave QUEUED jobs in the shared H2 context;
		// the queue primitives below must start from an empty queue.
		jobs.deleteAll();
	}

	@Test
	void claimAtomicallyPicksOldestQueuedJobsAndLeavesThemRunning() {
		UUID figureId = figure(userId());
		UUID first = queuedJob(figureId, Instant.now().minusSeconds(10), 0);
		UUID second = queuedJob(figureId, Instant.now(), 0);

		UUID leaseOne = UUID.randomUUID();
		assertEquals(1, jobs.claim(leaseOne, Instant.now().plusSeconds(60)));
		GenerationJobEntity claimedOne = jobs.findByLeaseToken(leaseOne).orElseThrow();
		assertEquals(first, claimedOne.getId(), "the oldest QUEUED job must be claimed first");
		assertEquals(JobStatus.RUNNING, claimedOne.getStatus());
		assertEquals(1, claimedOne.getAttempt());
		assertTrue(claimedOne.getLeaseExpiresAt().isAfter(Instant.now()));
		assertNotNull(claimedOne.getHeartbeatAt());

		UUID leaseTwo = UUID.randomUUID();
		assertEquals(1, jobs.claim(leaseTwo, Instant.now().plusSeconds(60)));
		GenerationJobEntity claimedTwo = jobs.findByLeaseToken(leaseTwo).orElseThrow();
		assertEquals(second, claimedTwo.getId());
		assertEquals(JobStatus.RUNNING, claimedTwo.getStatus());

		assertEquals(0, jobs.claim(UUID.randomUUID(), Instant.now().plusSeconds(60)),
			"no QUEUED job must be left");
	}

	@Test
	void claimSkipsJobsWithExhaustedAttempts() {
		UUID figureId = figure(userId());
		queuedJob(figureId, Instant.now(), 3);
		assertEquals(0, jobs.claim(UUID.randomUUID(), Instant.now().plusSeconds(60)));
	}

	@Test
	void claimWithoutJobsUpdatesNothing() {
		assertEquals(0, jobs.claim(UUID.randomUUID(), Instant.now().plusSeconds(60)));
	}

	@Test
	void heartbeatUpdatesOnlyMatchingLiveLease() {
		UUID figureId = figure(userId());
		UUID lease = UUID.randomUUID();
		UUID jobId = runningJob(figureId, lease, Instant.now().plusSeconds(30), 1);
		Instant extended = Instant.now().plusSeconds(60);

		assertEquals(0, jobs.heartbeat(jobId, UUID.randomUUID(), extended), "foreign token must not extend");
		assertEquals(1, jobs.heartbeat(jobId, lease, extended));
		GenerationJobEntity updated = jobs.findById(jobId).orElseThrow();
		assertNotNull(updated.getHeartbeatAt());
		assertTrue(Math.abs(java.time.Duration.between(extended, updated.getLeaseExpiresAt()).toNanos()) < 1_000_000);
	}

	@Test
	void requeueReturnsExpiredLeasesToQueueButKeepsFreshOnes() {
		UUID figureId = figure(userId());
		UUID expired = runningJob(figureId, UUID.randomUUID(), Instant.now().minusSeconds(1), 1);
		UUID fresh = runningJob(figureId, UUID.randomUUID(), Instant.now().plusSeconds(60), 1);

		assertEquals(1, jobs.requeueExpired());
		GenerationJobEntity requeued = jobs.findById(expired).orElseThrow();
		assertEquals(JobStatus.QUEUED, requeued.getStatus());
		assertNull(requeued.getLeaseToken());
		assertNull(requeued.getLeaseExpiresAt());
		assertEquals(JobStatus.RUNNING, jobs.findById(fresh).orElseThrow().getStatus());
	}

	@Test
	void failExhaustedMarksExpiredLeasesWithAllAttemptsUsedAsFailed() {
		UUID figureId = figure(userId());
		UUID exhausted = runningJob(figureId, UUID.randomUUID(), Instant.now().minusSeconds(1), 3);
		UUID retryable = runningJob(figureId, UUID.randomUUID(), Instant.now().minusSeconds(1), 2);

		assertEquals(1, jobs.failExhausted());
		GenerationJobEntity failed = jobs.findById(exhausted).orElseThrow();
		assertEquals(JobStatus.FAILED, failed.getStatus());
		assertEquals("retries exhausted (lease lost)", failed.getErrorMessage());
		assertNull(failed.getLeaseToken());
		assertEquals(JobStatus.RUNNING, jobs.findById(retryable).orElseThrow().getStatus(),
			"a job with attempts left must wait for the requeue sweep");
	}

	private UUID userId() {
		UserEntity user = new UserEntity();
		user.setId(UUID.randomUUID());
		user.setIssuer("http://localhost:8180/realms/waifu");
		user.setSubject(UUID.randomUUID().toString());
		user.setUsername("owner");
		user.setDisplayName("Owner");
		user.setCreatedAt(Instant.now());
		return users.saveAndFlush(user).getId();
	}

	private UUID figure(UUID userId) {
		FigureEntity figure = new FigureEntity();
		figure.setId(UUID.randomUUID());
		figure.setUserId(userId);
		figure.setOriginalKey("users/" + userId + "/figures/" + figure.getId() + "/original.jpg");
		figure.setMock(false);
		figure.setCreatedAt(Instant.now());
		figure.setUpdatedAt(Instant.now());
		return figures.saveAndFlush(figure).getId();
	}

	private UUID queuedJob(UUID figureId, Instant createdAt, int attempt) {
		GenerationJobEntity job = new GenerationJobEntity();
		job.setId(UUID.randomUUID());
		job.setFigureId(figureId);
		job.setStatus(JobStatus.QUEUED);
		job.setAttempt(attempt);
		job.setMaxAttempts(3);
		job.setCreatedAt(createdAt);
		job.setUpdatedAt(createdAt);
		return jobs.saveAndFlush(job).getId();
	}

	private UUID runningJob(UUID figureId, UUID leaseToken, Instant leaseExpiresAt, int attempt) {
		GenerationJobEntity job = new GenerationJobEntity();
		job.setId(UUID.randomUUID());
		job.setFigureId(figureId);
		job.setStatus(JobStatus.RUNNING);
		job.setAttempt(attempt);
		job.setMaxAttempts(3);
		job.setLeaseToken(leaseToken);
		job.setLeaseExpiresAt(leaseExpiresAt);
		job.setHeartbeatAt(Instant.now());
		job.setCreatedAt(Instant.now());
		job.setUpdatedAt(Instant.now());
		return jobs.saveAndFlush(job).getId();
	}
}
