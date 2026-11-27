package com.bdv_waifu.waifu_cloud.service;

import com.bdv_waifu.waifu_cloud.config.BackendProperties;
import com.bdv_waifu.waifu_cloud.config.FiguresProperties;
import com.bdv_waifu.waifu_cloud.config.JobsProperties;
import com.bdv_waifu.waifu_cloud.domain.*;
import com.bdv_waifu.waifu_cloud.dto.FigureDto;
import com.bdv_waifu.waifu_cloud.dto.FigureUploadDto;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.FigurePhotoEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.entity.ShareLinkEntity;
import com.bdv_waifu.waifu_cloud.exception.BadRequestException;
import com.bdv_waifu.waifu_cloud.exception.NotFoundException;
import com.bdv_waifu.waifu_cloud.exception.PayloadTooLargeException;
import com.bdv_waifu.waifu_cloud.mapper.FigureMapper;
import com.bdv_waifu.waifu_cloud.mapper.FigurePhotoMapper;
import com.bdv_waifu.waifu_cloud.mapper.JobMapper;
import com.bdv_waifu.waifu_cloud.repository.FigurePhotoRepository;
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
	private final FigurePhotoRepository photos;
	private final ObjectStorage storage;
	private final FigureMapper figureMapper;
	private final JobMapper jobMapper;
	private final FigurePhotoMapper photoMapper;
	private final FiguresProperties figureProperties;
	private final JobsProperties jobProperties;
	private final BackendProperties backend;
	private final TransactionTemplate transactions;

	public FigureService(FigureRepository figures, GenerationJobRepository jobs, ShareLinkRepository shares,
		FigurePhotoRepository photos, ObjectStorage storage, FigureMapper figureMapper, JobMapper jobMapper,
		FigurePhotoMapper photoMapper, FiguresProperties figureProperties, JobsProperties jobProperties,
		BackendProperties backend, PlatformTransactionManager manager) {
		this.figures = figures; this.jobs = jobs; this.shares = shares; this.photos = photos; this.storage = storage;
		this.figureMapper = figureMapper; this.jobMapper = jobMapper; this.photoMapper = photoMapper;
		this.figureProperties = figureProperties; this.jobProperties = jobProperties; this.backend = backend;
		this.transactions = new TransactionTemplate(manager);
		this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	/**
	 * Validates every photo, stores them all in the private bucket and only then commits
	 * the figure + photo + job records in one transaction: a storage failure creates
	 * nothing in the database, a database failure removes every stored object.
	 */
	public FigureUploadDto upload(UUID userId, List<MultipartFile> files, String quality) {
		Quality resolved = parseQuality(quality);
		if (files == null || files.isEmpty()) throw new BadRequestException("Передайте хотя бы одно фото");
		if (files.size() > figureProperties.maxPhotos())
			throw new BadRequestException("Нельзя загрузить больше " + figureProperties.maxPhotos() + " фото");
		List<DecodedImage> images = new ArrayList<>(files.size());
		for (int i = 0; i < files.size(); i++) images.add(validate(files.get(i), i + 1));

		UUID figureId = UUID.randomUUID();
		UUID jobId = UUID.randomUUID();
		Instant now = Instant.now();
		List<PhotoRecord> records = new ArrayList<>(images.size());
		for (int i = 0; i < images.size(); i++) {
			DecodedImage image = images.get(i);
			int ordinal = i + 1;
			String key = "users/" + userId + "/figures/" + figureId + "/photos/" + ordinal + "." + image.extension();
			try {
				storage.put(key, new ByteArrayInputStream(image.bytes()), image.bytes().length, image.contentType());
			} catch (RuntimeException failure) {
				deleteObjects(records);
				throw failure;
			}
			records.add(new PhotoRecord(ordinal, key));
		}
		// figures.original_key keeps the ordinal-1 frame for compatibility with existing code.
		String originalKey = records.get(0).key();
		try {
			transactions.executeWithoutResult(status -> {
				figures.save(figureMapper.toEntity(new FigureDomain(figureId, userId, originalKey, null, null,
					false, now, now)));
				for (PhotoRecord record : records)
					photos.save(photoMapper.toEntity(new FigurePhotoDomain(UUID.randomUUID(), figureId,
						record.key(), record.ordinal(), false, now)));
				jobs.save(jobMapper.toEntity(new GenerationJobDomain(jobId, figureId, JobStatus.QUEUED, resolved,
					0, jobProperties.maxAttempts(), null, null, null, null, now, now)));
			});
		} catch (RuntimeException failure) {
			// Never leave orphan objects behind when the records were not created.
			deleteObjects(records);
			throw failure;
		}
		return new FigureUploadDto(figureId, jobId, JobStatus.QUEUED.name(), records.size(), resolved.stored());
	}

	public List<FigureDto> list(UUID userId) {
		List<FigureEntity> owned = figures.findByUserIdOrderByCreatedAtDesc(userId);
		if (owned.isEmpty()) return List.of();
		List<UUID> ids = owned.stream().map(FigureEntity::getId).toList();
		Map<UUID, GenerationJobEntity> jobByFigure = jobs.findAllByFigureIdIn(ids).stream()
			.collect(Collectors.toMap(GenerationJobEntity::getFigureId, Function.identity(), (a, b) -> b));
		Map<UUID, ShareLinkEntity> shareByFigure = shares.findAllByFigureIdIn(ids).stream()
			.collect(Collectors.toMap(ShareLinkEntity::getFigureId, Function.identity(), (a, b) -> b));
		Map<UUID, List<FigurePhotoEntity>> photosByFigure = photos.findAllByFigureIdIn(ids).stream()
			.collect(Collectors.groupingBy(FigurePhotoEntity::getFigureId));
		return owned.stream().map(figure -> {
			GenerationJobEntity job = jobByFigure.get(figure.getId());
			ShareLinkEntity share = shareByFigure.get(figure.getId());
			List<FigurePhotoEntity> figurePhotos = photosByFigure.getOrDefault(figure.getId(), List.of());
			return new FigureDto(figure.getId(), job == null ? JobStatus.QUEUED.name() : job.getStatus().name(),
				job == null ? Quality.AUTO.stored() : job.getQuality(),
				figure.getModelKey() != null, figure.isMock(),
				share == null ? null : share.getToken(),
				share == null ? null : backend.url() + "/f/" + share.getToken(),
				figure.getCreatedAt(), figurePhotos.size(), selectedOrdinal(figurePhotos));
		}).toList();
	}

	/** Owner-only model access; 404 when the figure is absent, foreign or has no model yet. */
	public StoredObjectDomain openModel(UUID userId, UUID figureId) {
		FigureEntity figure = figures.findByIdAndUserId(figureId, userId)
			.orElseThrow(() -> new NotFoundException("Фигура не найдена"));
		if (figure.getModelKey() == null) throw new NotFoundException("Модель ещё не готова");
		return storage.open(figure.getModelKey());
	}

	private static Integer selectedOrdinal(List<FigurePhotoEntity> figurePhotos) {
		return figurePhotos.stream().filter(FigurePhotoEntity::isSelected)
			.map(FigurePhotoEntity::getOrdinal).findFirst().orElse(null);
	}

	/** Case-insensitive quality preset; null/blank means auto; unknown values are a 400 listing the allowed set. */
	private static Quality parseQuality(String quality) {
		try {
			return Quality.from(quality);
		} catch (IllegalArgumentException failure) {
			throw new BadRequestException("quality: неизвестное значение '" + quality
				+ "'; допустимые — " + Quality.allowedList());
		}
	}

	private void deleteObjects(List<PhotoRecord> records) {
		for (PhotoRecord record : records) {
			try { storage.delete(record.key()); } catch (RuntimeException ignored) { }
		}
	}

	private DecodedImage validate(MultipartFile file, int ordinal) {
		if (file == null || file.isEmpty()) throw new BadRequestException("фото " + ordinal + ": файл не передан");
		if (file.getSize() > figureProperties.maxUploadBytes())
			throw new PayloadTooLargeException("фото " + ordinal + ": файл больше " + figureProperties.maxUploadBytes() + " байт");
		byte[] bytes;
		try {
			bytes = file.getBytes();
		} catch (IOException failure) {
			throw new BadRequestException("фото " + ordinal + ": файл не читается");
		}
		if (bytes.length > figureProperties.maxUploadBytes())
			throw new PayloadTooLargeException("фото " + ordinal + ": файл больше " + figureProperties.maxUploadBytes() + " байт");
		String contentType;
		String extension;
		if (startsWith(bytes, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF})) {
			contentType = "image/jpeg"; extension = "jpg";
		} else if (startsWith(bytes, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47})) {
			contentType = "image/png"; extension = "png";
		} else {
			throw new BadRequestException("фото " + ordinal + ": файл не является изображением JPEG или PNG");
		}
		try (var input = new ByteArrayInputStream(bytes)) {
			if (ImageIO.read(input) == null)
				throw new BadRequestException("фото " + ordinal + ": не удалось декодировать изображение");
		} catch (IOException failure) {
			throw new BadRequestException("фото " + ordinal + ": не удалось декодировать изображение");
		}
		return new DecodedImage(bytes, contentType, extension);
	}

	private boolean startsWith(byte[] content, byte[] prefix) {
		if (content.length < prefix.length) return false;
		for (int i = 0; i < prefix.length; i++) if (content[i] != prefix[i]) return false;
		return true;
	}

	private record DecodedImage(byte[] bytes, String contentType, String extension) { }
	private record PhotoRecord(int ordinal, String key) { }
}
