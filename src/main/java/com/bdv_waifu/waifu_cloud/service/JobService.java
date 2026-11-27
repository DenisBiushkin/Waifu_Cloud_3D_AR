package com.bdv_waifu.waifu_cloud.service;

import com.bdv_waifu.waifu_cloud.config.JobsProperties;
import com.bdv_waifu.waifu_cloud.domain.JobStatus;
import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import com.bdv_waifu.waifu_cloud.dto.*;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.FigurePhotoEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.exception.BadRequestException;
import com.bdv_waifu.waifu_cloud.exception.ConflictException;
import com.bdv_waifu.waifu_cloud.exception.NotFoundException;
import com.bdv_waifu.waifu_cloud.repository.FigurePhotoRepository;
import com.bdv_waifu.waifu_cloud.repository.FigureRepository;
import com.bdv_waifu.waifu_cloud.repository.GenerationJobRepository;
import com.bdv_waifu.waifu_cloud.storage.ObjectStorage;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class JobService {
	private final GenerationJobRepository jobs;
	private final FigureRepository figures;
	private final FigurePhotoRepository photos;
	private final ObjectStorage storage;
	private final JobsProperties properties;
	private final TransactionTemplate transactions;

	public JobService(GenerationJobRepository jobs, FigureRepository figures, FigurePhotoRepository photos,
		ObjectStorage storage, JobsProperties properties, PlatformTransactionManager manager) {
		this.jobs = jobs; this.figures = figures; this.photos = photos; this.storage = storage;
		this.properties = properties;
		this.transactions = new TransactionTemplate(manager);
		this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	public JobStatusDto status(UUID userId, UUID jobId) {
		GenerationJobEntity job = jobOrNotFound(jobId);
		FigureEntity figure = figures.findById(job.getFigureId()).orElseThrow(() -> new NotFoundException("Фигура не найдена"));
		if (!figure.getUserId().equals(userId)) throw new NotFoundException("Задание не найдено");
		List<FigurePhotoEntity> figurePhotos = photos.findByFigureIdOrderByOrdinalAsc(figure.getId());
		return new JobStatusDto(job.getId(), job.getStatus().name(), job.getQuality(), job.getAttempt(),
			job.getErrorMessage(), figure.isMock(), figurePhotos.size(), selectedOrdinal(figurePhotos));
	}

	/** Atomically claims the oldest QUEUED job with attempts left, or 404 when the queue is empty. */
	@Transactional
	public ClaimJobDto claim() {
		UUID leaseToken = UUID.randomUUID();
		Instant leaseExpiresAt = Instant.now().plusSeconds(properties.leaseSeconds());
		if (jobs.claim(leaseToken, leaseExpiresAt) == 0) throw new NotFoundException("В очереди нет заданий");
		GenerationJobEntity job = jobs.findByLeaseToken(leaseToken)
			.orElseThrow(() -> new IllegalStateException("Задание не найдено после захвата"));
		List<PhotoRefDto> refs = photos.findByFigureIdOrderByOrdinalAsc(job.getFigureId()).stream()
			.map(photo -> new PhotoRefDto(photo.getOrdinal(),
				"/internal/jobs/" + job.getId() + "/source/" + photo.getOrdinal()))
			.toList();
		return new ClaimJobDto(job.getId(), job.getFigureId(), job.getQuality(), job.getAttempt(), leaseToken,
			properties.leaseSeconds(), "/internal/jobs/" + job.getId() + "/source", refs);
	}

	@Transactional
	public HeartbeatResponse heartbeat(UUID jobId, HeartbeatRequest request) {
		GenerationJobEntity job = jobOrNotFound(jobId);
		requireLease(job, request.leaseToken());
		Instant expiresAt = Instant.now().plusSeconds(properties.leaseSeconds());
		jobs.heartbeat(jobId, request.leaseToken(), expiresAt);
		return new HeartbeatResponse(properties.leaseSeconds());
	}

	public StoredObjectDomain source(UUID jobId, UUID leaseToken, int ordinal) {
		GenerationJobEntity job = jobOrNotFound(jobId);
		requireLease(job, leaseToken);
		FigureEntity figure = figures.findById(job.getFigureId()).orElseThrow(() -> new NotFoundException("Фигура не найдена"));
		FigurePhotoEntity photo = photos.findByFigureIdAndOrdinal(figure.getId(), ordinal)
			.orElseThrow(() -> new NotFoundException("Фото не найдено"));
		return storage.open(photo.getS3Key());
	}

	/**
	 * Fencing is checked before the storage write and again inside the commit
	 * transaction, so model_key, the selected photo and DONE stay atomic even under
	 * concurrent calls. An unknown selectedOrdinal is a 400 and leaves the job RUNNING.
	 */
	public CompleteJobResultDto complete(UUID jobId, UUID leaseToken, boolean mock, int selectedOrdinal,
		MultipartFile modelFile) {
		GenerationJobEntity job = jobOrNotFound(jobId);
		FigureEntity figure = figures.findById(job.getFigureId()).orElseThrow(() -> new NotFoundException("Фигура не найдена"));
		requireLease(job, leaseToken);
		byte[] model = readModel(modelFile);
		List<FigurePhotoEntity> figurePhotos = photos.findByFigureIdOrderByOrdinalAsc(figure.getId());
		if (figurePhotos.stream().noneMatch(photo -> photo.getOrdinal() == selectedOrdinal))
			throw new BadRequestException("Фото с номером " + selectedOrdinal + " не существует");
		String modelKey = "users/" + figure.getUserId() + "/figures/" + figure.getId() + "/model.glb";
		storage.put(modelKey, new ByteArrayInputStream(model), model.length, "model/gltf-binary");
		transactions.executeWithoutResult(status -> {
			GenerationJobEntity fresh = jobOrNotFound(jobId);
			requireLease(fresh, leaseToken);
			FigureEntity figureInTx = figures.findById(figure.getId())
				.orElseThrow(() -> new NotFoundException("Фигура не найдена"));
			figureInTx.setModelKey(modelKey);
			figureInTx.setModelContentType("model/gltf-binary");
			figureInTx.setMock(mock);
			figurePhotos.forEach(photo -> photo.setSelected(photo.getOrdinal() == selectedOrdinal));
			photos.saveAll(figurePhotos);
			fresh.setStatus(JobStatus.DONE);
			fresh.setLeaseToken(null);
			fresh.setLeaseExpiresAt(null);
			jobs.save(fresh);
			figures.save(figureInTx);
		});
		return new CompleteJobResultDto(JobStatus.DONE.name(), selectedOrdinal);
	}

	@Transactional
	public CompleteJobResultDto fail(UUID jobId, FailJobRequest request) {
		GenerationJobEntity job = jobOrNotFound(jobId);
		requireLease(job, request.leaseToken());
		job.setStatus(JobStatus.FAILED);
		job.setLeaseToken(null);
		job.setLeaseExpiresAt(null);
		job.setErrorMessage(request.errorMessage());
		jobs.save(job);
		return new CompleteJobResultDto(JobStatus.FAILED.name(), null);
	}

	/** Periodically returns lost leases to the queue or fails jobs with exhausted attempts. */
	@Scheduled(fixedDelayString = "${app.jobs.requeue-delay-ms:30000}")
	@Transactional
	public void requeueExpiredJobs() {
		jobs.requeueExpired();
		jobs.failExhausted();
	}

	private static Integer selectedOrdinal(List<FigurePhotoEntity> figurePhotos) {
		return figurePhotos.stream().filter(FigurePhotoEntity::isSelected)
			.map(FigurePhotoEntity::getOrdinal).findFirst().orElse(null);
	}

	private GenerationJobEntity jobOrNotFound(UUID jobId) {
		return jobs.findById(jobId).orElseThrow(() -> new NotFoundException("Задание не найдено"));
	}

	private void requireLease(GenerationJobEntity job, UUID leaseToken) {
		boolean valid = job.getStatus() == JobStatus.RUNNING && job.getLeaseToken() != null
			&& job.getLeaseToken().equals(leaseToken) && job.getLeaseExpiresAt() != null
			&& job.getLeaseExpiresAt().isAfter(Instant.now());
		if (!valid) throw new ConflictException("Недействительный или просроченный lease token");
	}

	private byte[] readModel(MultipartFile modelFile) {
		if (modelFile == null || modelFile.isEmpty()) throw new BadRequestException("Файл модели не передан");
		try {
			return modelFile.getBytes();
		} catch (IOException failure) {
			throw new BadRequestException("Файл модели не читается");
		}
	}
}
