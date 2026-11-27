package com.bdv_waifu.waifu_cloud.service;

import com.bdv_waifu.waifu_cloud.config.BackendProperties;
import com.bdv_waifu.waifu_cloud.config.FiguresProperties;
import com.bdv_waifu.waifu_cloud.config.JobsProperties;
import com.bdv_waifu.waifu_cloud.domain.*;
import com.bdv_waifu.waifu_cloud.dto.FigureDto;
import com.bdv_waifu.waifu_cloud.dto.FigureUploadDto;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.entity.ShareLinkEntity;
import com.bdv_waifu.waifu_cloud.exception.BadRequestException;
import com.bdv_waifu.waifu_cloud.exception.NotFoundException;
import com.bdv_waifu.waifu_cloud.exception.PayloadTooLargeException;
import com.bdv_waifu.waifu_cloud.mapper.FigureMapper;
import com.bdv_waifu.waifu_cloud.mapper.JobMapper;
import com.bdv_waifu.waifu_cloud.repository.FigureRepository;
import com.bdv_waifu.waifu_cloud.repository.GenerationJobRepository;
import com.bdv_waifu.waifu_cloud.repository.ShareLinkRepository;
import com.bdv_waifu.waifu_cloud.storage.ObjectStorage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class FigureService {
	private final FigureRepository figures;
	private final GenerationJobRepository jobs;
	private final ShareLinkRepository shares;
	private final ObjectStorage storage;
	private final FigureMapper figureMapper;
	private final JobMapper jobMapper;
	private final FiguresProperties figureProperties;
	private final JobsProperties jobProperties;
	private final BackendProperties backend;
	private final TransactionTemplate transactions;

	public FigureService(FigureRepository figures, GenerationJobRepository jobs, ShareLinkRepository shares,
		ObjectStorage storage, FigureMapper figureMapper, JobMapper jobMapper, FiguresProperties figureProperties,
		JobsProperties jobProperties, BackendProperties backend, PlatformTransactionManager manager) {
		this.figures = figures; this.jobs = jobs; this.shares = shares; this.storage = storage;
		this.figureMapper = figureMapper; this.jobMapper = jobMapper; this.figureProperties = figureProperties;
		this.jobProperties = jobProperties; this.backend = backend;
		this.transactions = new TransactionTemplate(manager);
		this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	/**
	 * Validates the photo, stores it in the private bucket and only then commits
	 * the figure + job records: a storage failure creates nothing in the database.
	 */
	public FigureUploadDto upload(UUID userId, MultipartFile file) {
		DecodedImage image = validate(file);
		UUID figureId = UUID.randomUUID();
		UUID jobId = UUID.randomUUID();
		String originalKey = "users/" + userId + "/figures/" + figureId + "/original." + image.extension();
		Instant now = Instant.now();

		storage.put(originalKey, new ByteArrayInputStream(image.bytes()), image.bytes().length, image.contentType());
		try {
			transactions.executeWithoutResult(status -> {
				figures.save(figureMapper.toEntity(new FigureDomain(figureId, userId, originalKey, null, null,
					false, now, now)));
				jobs.save(jobMapper.toEntity(new GenerationJobDomain(jobId, figureId, JobStatus.QUEUED, 0,
					jobProperties.maxAttempts(), null, null, null, null, now, now)));
			});
		} catch (RuntimeException failure) {
			// Never leave an orphan object behind when the records were not created.
			try { storage.delete(originalKey); } catch (RuntimeException ignored) { }
			throw failure;
		}
		return new FigureUploadDto(figureId, jobId, JobStatus.QUEUED.name());
	}

	public List<FigureDto> list(UUID userId) {
		List<FigureEntity> owned = figures.findByUserIdOrderByCreatedAtDesc(userId);
		if (owned.isEmpty()) return List.of();
		List<UUID> ids = owned.stream().map(FigureEntity::getId).toList();
		Map<UUID, GenerationJobEntity> jobByFigure = jobs.findAllByFigureIdIn(ids).stream()
			.collect(Collectors.toMap(GenerationJobEntity::getFigureId, Function.identity(), (a, b) -> b));
		Map<UUID, ShareLinkEntity> shareByFigure = shares.findAllByFigureIdIn(ids).stream()
			.collect(Collectors.toMap(ShareLinkEntity::getFigureId, Function.identity(), (a, b) -> b));
		return owned.stream().map(figure -> {
			GenerationJobEntity job = jobByFigure.get(figure.getId());
			ShareLinkEntity share = shareByFigure.get(figure.getId());
			return new FigureDto(figure.getId(), job == null ? JobStatus.QUEUED.name() : job.getStatus().name(),
				figure.getModelKey() != null, figure.isMock(),
				share == null ? null : share.getToken(),
				share == null ? null : backend.url() + "/f/" + share.getToken(),
				figure.getCreatedAt());
		}).toList();
	}

	/** Owner-only model access; 404 when the figure is absent, foreign or has no model yet. */
	public StoredObjectDomain openModel(UUID userId, UUID figureId) {
		FigureEntity figure = figures.findByIdAndUserId(figureId, userId)
			.orElseThrow(() -> new NotFoundException("Фигура не найдена"));
		if (figure.getModelKey() == null) throw new NotFoundException("Модель ещё не готова");
		return storage.open(figure.getModelKey());
	}

	private DecodedImage validate(MultipartFile file) {
		if (file == null || file.isEmpty()) throw new BadRequestException("Файл не передан");
		if (file.getSize() > figureProperties.maxUploadBytes())
			throw new PayloadTooLargeException("Файл больше " + figureProperties.maxUploadBytes() + " байт");
		byte[] bytes;
		try {
			bytes = file.getBytes();
		} catch (IOException failure) {
			throw new BadRequestException("Файл не читается");
		}
		if (bytes.length > figureProperties.maxUploadBytes())
			throw new PayloadTooLargeException("Файл больше " + figureProperties.maxUploadBytes() + " байт");
		String contentType;
		String extension;
		if (startsWith(bytes, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})) {
			contentType = "image/jpeg"; extension = "jpg";
		} else if (startsWith(bytes, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47})) {
			contentType = "image/png"; extension = "png";
		} else {
			throw new BadRequestException("Файл не является изображением JPEG или PNG");
		}
		try (var input = new ByteArrayInputStream(bytes)) {
			if (ImageIO.read(input) == null)
				throw new BadRequestException("Не удалось декодировать изображение");
		} catch (IOException failure) {
			throw new BadRequestException("Не удалось декодировать изображение");
		}
		return new DecodedImage(bytes, contentType, extension);
	}

	private boolean startsWith(byte[] content, byte[] prefix) {
		if (content.length < prefix.length) return false;
		for (int i = 0; i < prefix.length; i++) if (content[i] != prefix[i]) return false;
		return true;
	}

	private record DecodedImage(byte[] bytes, String contentType, String extension) { }
}
