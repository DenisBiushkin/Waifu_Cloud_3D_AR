package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.config.JobsProperties;
import com.bdv_waifu.waifu_cloud.domain.JobStatus;
import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import com.bdv_waifu.waifu_cloud.dto.FailJobRequest;
import com.bdv_waifu.waifu_cloud.dto.HeartbeatRequest;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.FigurePhotoEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.exception.BadRequestException;
import com.bdv_waifu.waifu_cloud.exception.ConflictException;
import com.bdv_waifu.waifu_cloud.exception.NotFoundException;
import com.bdv_waifu.waifu_cloud.repository.FigurePhotoRepository;
import com.bdv_waifu.waifu_cloud.repository.FigureRepository;
import com.bdv_waifu.waifu_cloud.repository.GenerationJobRepository;
import com.bdv_waifu.waifu_cloud.service.JobService;
import com.bdv_waifu.waifu_cloud.storage.ObjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
	private FigurePhotoRepository photos;
	private ObjectStorage storage;
	private JobService service;
	private GenerationJobEntity runningJob;
	private FigureEntity figure;
	private FigurePhotoEntity photoOne;
	private FigurePhotoEntity photoTwo;

	@BeforeEach
	void setUp() {
		jobs = mock(GenerationJobRepository.class);
		figures = mock(FigureRepository.class);
		photos = mock(FigurePhotoRepository.class);
		storage = mock(ObjectStorage.class);
		service = new JobService(jobs, figures, photos, storage, new JobsProperties(60, 3, 30000),
			mock(PlatformTransactionManager.class));
		figure = new FigureEntity();
		figure.setId(FIGURE_ID);
		figure.setUserId(OWNER);
		figure.setOriginalKey("users/" + OWNER + "/figures/" + FIGURE_ID + "/photos/1.jpg");
		photoOne = photo(1, figure.getOriginalKey(), false);
		photoTwo = photo(2, "users/" + OWNER + "/figures/" + FIGURE_ID + "/photos/2.png", false);
		runningJob = job(JobStatus.RUNNING, 1, LEASE, Instant.now().plusSeconds(30));
		when(figures.findById(FIGURE_ID)).thenReturn(Optional.of(figure));
		when(photos.findByFigureIdOrderByOrdinalAsc(FIGURE_ID)).thenReturn(List.of(photoOne, photoTwo));
		when(photos.findByFigureIdAndOrdinal(FIGURE_ID, 1)).thenReturn(Optional.of(photoOne));
		when(photos.findByFigureIdAndOrdinal(FIGURE_ID, 2)).thenReturn(Optional.of(photoTwo));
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
		var result = service.complete(JOB_ID, LEASE, true, 1,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", glb));

		assertEquals(JobStatus.DONE.name(), result.status());
		assertEquals(1, result.selectedOrdinal());
		verify(storage).put(eq("users/" + OWNER + "/figures/" + FIGURE_ID + "/model.glb"),
			any(ByteArrayInputStream.class), eq((long) glb.length), eq("model/gltf-binary"));
		assertEquals(JobStatus.DONE, runningJob.getStatus());
		assertNull(runningJob.getLeaseToken());
		assertEquals("users/" + OWNER + "/figures/" + FIGURE_ID + "/model.glb", figure.getModelKey());
		assertEquals("model/gltf-binary", figure.getModelContentType());
		assertTrue(figure.isMock());
	}

	@Test
	void completeMarksOnlySelectedOrdinalPhoto() {
		byte[] glb = "glTF-binary-content".getBytes();
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		var result = service.complete(JOB_ID, LEASE, false, 2,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", glb));

		assertEquals(JobStatus.DONE.name(), result.status());
		assertEquals(2, result.selectedOrdinal());
		assertFalse(photoOne.isSelected());
		assertTrue(photoTwo.isSelected());
		var captor = ArgumentCaptor.forClass(Iterable.class);
		verify(photos).saveAll(captor.capture());
		List<FigurePhotoEntity> saved = new ArrayList<>();
		captor.getValue().forEach(item -> saved.add((FigurePhotoEntity) item));
		assertTrue(saved.contains(photoOne));
		assertTrue(saved.contains(photoTwo));
	}

	@Test
	void completeRejectsUnknownSelectedOrdinalAndKeepsJobRunning() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(BadRequestException.class, () -> service.complete(JOB_ID, LEASE, false, 99,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", new byte[]{1, 2, 3})));
		assertEquals(JobStatus.RUNNING, runningJob.getStatus());
		assertNotNull(runningJob.getLeaseToken());
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
		verify(photos, never()).saveAll(any());
	}

	@Test
	void completeRejectsInvalidLeaseAndStoresNothing() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(ConflictException.class, () -> service.complete(JOB_ID, UUID.randomUUID(), false, 1,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", new byte[]{1, 2, 3})));
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
		verify(figures, never()).save(any());
	}

	@Test
	void completeRejectsExpiredLease() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.RUNNING, 1, LEASE, Instant.now().minusSeconds(5))));
		assertThrows(ConflictException.class, () -> service.complete(JOB_ID, LEASE, false, 1,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", new byte[]{1})));
	}

	@Test
	void completeRejectsAlreadyFinishedJob() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(job(JobStatus.DONE, 1, null, null)));
		assertThrows(ConflictException.class, () -> service.complete(JOB_ID, LEASE, false, 1,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", new byte[]{1})));
	}

	@Test
	void completeRejectsEmptyModelFile() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(BadRequestException.class, () -> service.complete(JOB_ID, LEASE, false, 1,
			new MockMultipartFile("model", "model.glb", "model/gltf-binary", new byte[0])));
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
	}

	@Test
	void failMarksJobFailedWithMessage() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		var result = service.fail(JOB_ID, new FailJobRequest(LEASE, "TripoSR exploded"));
		assertEquals(JobStatus.FAILED.name(), result.status());
		assertNull(result.selectedOrdinal());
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
	void claimReturnsAllPhotosOrderedByOrdinal() {
		when(jobs.claim(any(UUID.class), any(Instant.class))).thenReturn(1);
		when(jobs.findByLeaseToken(any(UUID.class))).thenReturn(Optional.of(runningJob));
		var claimed = service.claim();
		assertEquals(JOB_ID, claimed.jobId());
		assertEquals(FIGURE_ID, claimed.figureId());
		assertEquals("auto", claimed.quality());
		assertEquals(1, claimed.attempt());
		assertEquals(60, claimed.leaseSeconds());
		assertNotNull(claimed.leaseToken());
		// Legacy field kept for old workers: first photo without ordinal.
		assertEquals("/internal/jobs/" + JOB_ID + "/source", claimed.sourceUrl());
		assertEquals(2, claimed.photos().size());
		assertEquals(1, claimed.photos().get(0).ordinal());
		assertEquals("/internal/jobs/" + JOB_ID + "/source/1", claimed.photos().get(0).sourceUrl());
		assertEquals(2, claimed.photos().get(1).ordinal());
		assertEquals("/internal/jobs/" + JOB_ID + "/source/2", claimed.photos().get(1).sourceUrl());

		when(jobs.claim(any(UUID.class), any(Instant.class))).thenReturn(0);
		assertThrows(NotFoundException.class, () -> service.claim());
	}

	@Test
	void sourceReturnsPhotoBytesByOrdinal() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		StoredObjectDomain second = new StoredObjectDomain(photoTwo.getS3Key(), 10, "image/png",
			new ByteArrayInputStream(new byte[10]));
		when(storage.open(photoTwo.getS3Key())).thenReturn(second);
		var opened = service.source(JOB_ID, LEASE, 2);
		assertSame(second, opened);
		verify(storage).open(photoTwo.getS3Key());
	}

	@Test
	void sourceReturnsFirstPhotoForOrdinalOne() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		StoredObjectDomain first = new StoredObjectDomain(photoOne.getS3Key(), 10, "image/jpeg",
			new ByteArrayInputStream(new byte[10]));
		when(storage.open(photoOne.getS3Key())).thenReturn(first);
		assertSame(first, service.source(JOB_ID, LEASE, 1));
		verify(storage).open(photoOne.getS3Key());
	}

	@Test
	void sourceRejectsUnknownOrdinalWith404() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(NotFoundException.class, () -> service.source(JOB_ID, LEASE, 99));
		verify(storage, never()).open(anyString());
	}

	@Test
	void sourceRejectsInvalidLease() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(ConflictException.class, () -> service.source(JOB_ID, UUID.randomUUID(), 1));
		verify(storage, never()).open(anyString());
	}

	@Test
	void statusReportsPhotoCountAndSelectedOrdinal() {
		photoOne.setSelected(true);
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		var status = service.status(OWNER, JOB_ID);
		assertEquals("auto", status.quality());
		assertEquals(2, status.photoCount());
		assertEquals(1, status.selectedOrdinal());
	}

	@Test
	void claimAndStatusForwardStoredQuality() {
		runningJob.setQuality("high");
		when(jobs.claim(any(UUID.class), any(Instant.class))).thenReturn(1);
		when(jobs.findByLeaseToken(any(UUID.class))).thenReturn(Optional.of(runningJob));
		assertEquals("high", service.claim().quality());
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertEquals("high", service.status(OWNER, JOB_ID).quality());
	}

	@Test
	void statusHidesJobFromForeignUser() {
		when(jobs.findById(JOB_ID)).thenReturn(Optional.of(runningJob));
		assertThrows(NotFoundException.class, () -> service.status(UUID.randomUUID(), JOB_ID));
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

	private FigurePhotoEntity photo(int ordinal, String s3Key, boolean selected) {
		FigurePhotoEntity photo = new FigurePhotoEntity();
		photo.setId(UUID.randomUUID());
		photo.setFigureId(FIGURE_ID);
		photo.setS3Key(s3Key);
		photo.setOrdinal(ordinal);
		photo.setSelected(selected);
		photo.setCreatedAt(Instant.now());
		return photo;
	}
}
