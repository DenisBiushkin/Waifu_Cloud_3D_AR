package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.config.JobsProperties;
import com.bdv_waifu.waifu_cloud.domain.JobStatus;
import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import com.bdv_waifu.waifu_cloud.dto.FailJobRequest;
import com.bdv_waifu.waifu_cloud.dto.HeartbeatRequest;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.exception.BadRequestException;
import com.bdv_waifu.waifu_cloud.exception.ConflictException;
import com.bdv_waifu.waifu_cloud.exception.NotFoundException;
import com.bdv_waifu.waifu_cloud.repository.FigureRepository;
import com.bdv_waifu.waifu_cloud.repository.GenerationJobRepository;
import com.bdv_waifu.waifu_cloud.service.JobService;
import com.bdv_waifu.waifu_cloud.storage.ObjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class JobServiceTests {
	private static final UUID JOB_ID = UUID.randomUUID();
	private static final UUID FIGURE_ID = UUID.randomUUID();
	private static final UUID OWNER = UUID.randomUUID();
	private static final UUID LEASE = UUID.randomUUID();
	private GenerationJobRepository jobs;
	private FigureRepository figures;
	private ObjectStorage storage;
	private JobService service;
	private GenerationJobEntity runningJob;
	private FigureEntity figure;

	@BeforeEach
	void setUp() {
		jobs = mock(GenerationJobRepository.class);
		figures = mock(FigureRepository.class);
		storage = mock(ObjectStorage.class);
		service = new JobService(jobs, figures, storage, new JobsProperties(60, 3, 30000),
			mock(PlatformTransactionManager.class));
		figure = new FigureEntity();
		figure.setId(FIGURE_ID);
		figure.setUserId(OWNER);
		figure.setOriginalKey("users/" + OWNER + "/figures/" + FIGURE_ID + "/original.jpg");
		runningJob = job(JobStatus.RUNNING, 1, LEASE, Instant.now().plusSeconds(30));
		when(figures.findById(FIGURE_ID)).thenReturn(Optional.of(figure));
	}

	@Test
	void heartbeatExtendsValidLease() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		var response = service.heartbeat(JOB_ID, new HeartbeatRequest(LEASE));
		assertEquals(60, response.leaseSeconds());
		verify(jobs).heartbeat(eq(JOB_ID), eq(LEASE), argThat(expires -> expires.isAfter(Instant.now().plusSeconds(55))));
	}

	@Test
	void heartbeatRejectsUnknownToken() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(ConflictException.class,
			() -> service.heartbeat(JOB_ID, new HeartbeatRequest(UUID.randomUUID())));
		verify(jobs, never()).heartbeat(any(), any(), any());
	}

	@Test
	void heartbeatRejectsExpiredLease() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.RUNNING, 1, LEASE, Instant.now().minusSeconds(1))));
		assertThrows(ConflictException.class, () -> service.heartbeat(JOB_ID, new HeartbeatRequest(LEASE)));
	}

	@Test
	void heartbeatRejectsNonRunningStatus() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DONE, 1, LEASE, Instant.now().plusSeconds(30))));
		assertThrows(ConflictException.class, () -> service.heartbeat(JOB_ID, new HeartbeatRequest(LEASE)));
	}

	@Test
	void heartbeatFailsWith404ForMissingJob() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.empty());
		assertThrows(NotFoundException.class, () -> service.heartbeat(JOB_ID, new HeartbeatRequest(LEASE)));
	}

	@Test
	void completeStoresGlbAndMarksJobDone() {
		byte[] glb = "glTF-binary-content".getBytes();
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		var result = service.complete(JOB_ID, LEASE, true,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", glb));

		assertEquals(JobStatus.DONE.name(), result.status());
		verify(storage).put(eq("users/" + OWNER + "/figures/" + FIGURE_ID + "/model.glb"),
			any(ByteArrayInputStream.class), eq((long) glb.length), eq("model/gltf-binary"));
		assertEquals(JobStatus.DONE, runningJob.getStatus());
		assertNull(runningJob.getLeaseToken());
		assertEquals("users/" + OWNER + "/figures/" + FIGURE_ID + "/model.glb", figure.getModelKey());
		assertEquals("model/gltf-binary", figure.getModelContentType());
		assertTrue(figure.isMock());
	}

	@Test
	void completeRejectsInvalidLeaseAndStoresNothing() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(ConflictException.class, () -> service.complete(JOB_ID, UUID.randomUUID(), false,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", new byte[]{1, 2, 3})));
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
		verify(figures, never()).save(any());
	}

	@Test
	void completeRejectsExpiredLease() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.RUNNING, 1, LEASE, Instant.now().minusSeconds(5))));
		assertThrows(ConflictException.class, () -> service.complete(JOB_ID, LEASE, false,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", new byte[]{1})));
	}

	@Test
	void completeRejectsAlreadyFinishedJob() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DONE, 1, null, null)));
		assertThrows(ConflictException.class, () -> service.complete(JOB_ID, LEASE, false,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", new byte[]{1})));
	}

	@Test
	void completeRejectsEmptyModelFile() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(BadRequestException.class, () -> service.complete(JOB_ID, LEASE, false,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", new byte[0])));
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
	}

	@Test
	void failMarksJobFailedWithMessage() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		var result = service.fail(JOB_ID, new FailJobRequest(LEASE, "TripoSR exploded"));
		assertEquals(JobStatus.FAILED.name(), result.status());
		assertEquals(JobStatus.FAILED, runningJob.getStatus());
		assertEquals("TripoSR exploded", runningJob.getErrorMessage());
		assertNull(runningJob.getLeaseToken());
	}

	@Test
	void failRejectsInvalidLease() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(ConflictException.class, () -> service.fail(JOB_ID, new FailJobRequest(UUID.randomUUID(), "x")));
		assertEquals(JobStatus.RUNNING, runningJob.getStatus());
	}

	@Test
	void claimReturnsClaimedJobOr404WhenQueueEmpty() {
		when(jobs.claim(any(UUID.class), any(Instant.class))).thenReturn(1);
		when(jobs.findByLeaseToken(any(UUID.class))).thenReturn(Optional.of(runningJob));
		var claimed = service.claim();
		assertEquals(JOB_ID, claimed.jobId());
		assertEquals(FIGURE_ID, claimed.figureId());
		assertEquals(1, claimed.attempt());
		assertEquals(60, claimed.leaseSeconds());
		assertEquals("/internal/jobs/" + JOB_ID + "/source", claimed.sourceUrl());
		assertNotNull(claimed.leaseToken());

		when(jobs.claim(any(UUID.class), any(Instant.class))).thenReturn(0);
		assertThrows(NotFoundException.class, () -> service.claim());
	}

	@Test
	void sourceReturnsOriginalWithValidLease() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		StoredObjectDomain original = new StoredObjectDomain(figure.getOriginalKey(), 10, "image/jpeg",
			new ByteArrayInputStream(new byte[10]));
		when(storage.open(figure.getOriginalKey())).thenReturn(original);
		var opened = service.source(JOB_ID, LEASE);
		assertSame(original, opened);
		verify(storage).open(figure.getOriginalKey());
	}

	@Test
	void sourceRejectsInvalidLease() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(ConflictException.class, () -> service.source(JOB_ID, UUID.randomUUID()));
		verify(storage, never()).open(anyString());
	}

	@Test
	void requeueSweepsExpiredLeasesAndExhaustedFailures() {
		when(jobs.requeueExpired()).thenReturn(4);
		when(jobs.failExhausted()).thenReturn(2);
		service.requeueExpiredJobs();
		verify(jobs).requeueExpired();
		verify(jobs).failExhausted();
	}

	private GenerationJobEntity job(JobStatus status, int attempt, UUID leaseToken, Instant leaseExpiresAt) {
		GenerationJobEntity job = new GenerationJobEntity();
		job.setId(JOB_ID);
		job.setFigureId(FIGURE_ID);
		job.setStatus(status);
		job.setAttempt(attempt);
		job.setMaxAttempts(3);
		job.setLeaseToken(leaseToken);
		job.setLeaseExpiresAt(leaseExpiresAt);
		job.setCreatedAt(Instant.now());
		job.setUpdatedAt(Instant.now());
		return job;
	}
}
