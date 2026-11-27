package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.config.BackendProperties;
import com.bdv_waifu.waifu_cloud.config.FiguresProperties;
import com.bdv_waifu.waifu_cloud.config.JobsProperties;
import com.bdv_waifu.waifu_cloud.domain.JobStatus;
import com.bdv_waifu.waifu_cloud.domain.StorageException;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.FigurePhotoEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.exception.BadRequestException;
import com.bdv_waifu.waifu_cloud.exception.PayloadTooLargeException;
import com.bdv_waifu.waifu_cloud.mapper.FigureMapperImpl;
import com.bdv_waifu.waifu_cloud.mapper.FigurePhotoMapperImpl;
import com.bdv_waifu.waifu_cloud.mapper.JobMapperImpl;
import com.bdv_waifu.waifu_cloud.repository.FigurePhotoRepository;
import com.bdv_waifu.waifu_cloud.repository.FigureRepository;
import com.bdv_waifu.waifu_cloud.repository.GenerationJobRepository;
import com.bdv_waifu.waifu_cloud.repository.ShareLinkRepository;
import com.bdv_waifu.waifu_cloud.service.FigureService;
import com.bdv_waifu.waifu_cloud.storage.ObjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FigureServiceTests {
	private static final UUID OWNER = UUID.randomUUID();
	private FigureRepository figures;
	private GenerationJobRepository jobs;
	private ShareLinkRepository shares;
	private FigurePhotoRepository photos;
	private ObjectStorage storage;
	private FigureService service;

	@BeforeEach
	void setUp() {
		figures = mock(FigureRepository.class);
		jobs = mock(GenerationJobRepository.class);
		shares = mock(ShareLinkRepository.class);
		photos = mock(FigurePhotoRepository.class);
		storage = mock(ObjectStorage.class);
		service = new FigureService(figures, jobs, shares, photos, storage,
			new FigureMapperImpl(), new JobMapperImpl(), new FigurePhotoMapperImpl(),
			new FiguresProperties(1024, 8), new JobsProperties(60, 3, 30000),
			new BackendProperties(URI.create("http://localhost:8080")), mock(PlatformTransactionManager.class));
	}

	@Test
	void uploadAcceptsJpegAndQueuesOneJob() throws Exception {
		byte[] bytes = jpeg();
		var result = service.upload(OWNER, List.of(file("photo.jpg", "image/jpeg", bytes)), null);

		assertEquals(JobStatus.QUEUED.name(), result.status());
		assertEquals("auto", result.quality());
		assertEquals(1, result.photoCount());
		assertNotNull(result.figureId());
		assertNotNull(result.jobId());
		verify(storage).put(argThat(key -> key.startsWith("users/" + OWNER + "/figures/")
			&& key.endsWith("/photos/1.jpg")), any(InputStream.class), eq((long) bytes.length), eq("image/jpeg"));
		var figureCaptor = ArgumentCaptor.forClass(FigureEntity.class);
		var photoCaptor = ArgumentCaptor.forClass(FigurePhotoEntity.class);
		var jobCaptor = ArgumentCaptor.forClass(GenerationJobEntity.class);
		verify(figures).save(figureCaptor.capture());
		verify(photos).save(photoCaptor.capture());
		verify(jobs).save(jobCaptor.capture());
		FigureEntity figure = figureCaptor.getValue();
		FigurePhotoEntity photo = photoCaptor.getValue();
		GenerationJobEntity job = jobCaptor.getValue();
		assertEquals(result.figureId(), figure.getId());
		assertEquals(OWNER, figure.getUserId());
		assertEquals(photo.getS3Key(), figure.getOriginalKey(), "figures.original_key keeps the ordinal-1 frame");
		assertEquals(figure.getId(), photo.getFigureId());
		assertEquals(1, photo.getOrdinal());
		assertFalse(photo.isSelected());
		assertEquals(result.jobId(), job.getId());
		assertEquals(figure.getId(), job.getFigureId());
		assertEquals(JobStatus.QUEUED, job.getStatus());
		assertEquals("auto", job.getQuality());
		assertEquals(0, job.getAttempt());
		assertEquals(3, job.getMaxAttempts());
	}

	@Test
	void uploadAcceptsPngWithPngContentType() throws Exception {
		byte[] bytes = png();
		var result = service.upload(OWNER, List.of(file("photo.png", "image/png", bytes)), null);
		assertEquals(JobStatus.QUEUED.name(), result.status());
		assertEquals(1, result.photoCount());
		verify(storage).put(argThat(key -> key.endsWith("/photos/1.png")),
			any(InputStream.class), eq((long) bytes.length), eq("image/png"));
	}

	@Test
	void uploadTwoPhotosCreatesTwoPhotoRowsAndOneJob() throws Exception {
		byte[] jpg = jpeg();
		byte[] png = png();
		var result = service.upload(OWNER, List.of(file("first.jpg", "image/jpeg", jpg),
			file("second.png", "image/png", png)), null);

		assertEquals(2, result.photoCount());
		verify(storage).put(argThat(key -> key.endsWith("/photos/1.jpg")),
			any(InputStream.class), eq((long) jpg.length), eq("image/jpeg"));
		verify(storage).put(argThat(key -> key.endsWith("/photos/2.png")),
			any(InputStream.class), eq((long) png.length), eq("image/png"));
		var photoCaptor = ArgumentCaptor.forClass(FigurePhotoEntity.class);
		verify(photos, times(2)).save(photoCaptor.capture());
		List<FigurePhotoEntity> saved = photoCaptor.getAllValues();
		assertEquals(List.of(1, 2), saved.stream().map(FigurePhotoEntity::getOrdinal).toList());
		assertTrue(saved.stream().noneMatch(FigurePhotoEntity::isSelected));
		assertEquals(result.figureId(), saved.get(0).getFigureId());
		verify(jobs, times(1)).save(any(GenerationJobEntity.class));
		verify(figures, times(1)).save(any(FigureEntity.class));
	}

	@Test
	void uploadRejectsContentWithoutJpegOrPngMagicBytes() {
		byte[] bytes = "not an image at all, just plain text".getBytes();
		assertThrows(BadRequestException.class, () -> service.upload(OWNER,
			List.of(file("x.jpg", "image/jpeg", bytes)), null));
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
		verify(figures, never()).save(any());
	}

	@Test
	void uploadRejectsFakeMagicBytesThatImageIoCannotDecode() {
		byte[] bytes = new byte[128];
		bytes[0] = (byte) 0xFF; bytes[1] = (byte) 0xD8; bytes[2] = (byte) 0xFF;
		for (int i = 3; i < bytes.length; i++) bytes[i] = 0x7F;
		assertThrows(BadRequestException.class, () -> service.upload(OWNER,
			List.of(file("fake.jpg", "image/jpeg", bytes)), null));
		verify(figures, never()).save(any());
	}

	@Test
	void uploadRejectsEmptyFile() {
		assertThrows(BadRequestException.class,
			() -> service.upload(OWNER, List.of(file("empty.jpg", "image/jpeg", new byte[0])), null));
	}

	@Test
	void uploadRejectsFileAboveConfiguredLimit() {
		byte[] bytes = new byte[2048];
		assertThrows(PayloadTooLargeException.class,
			() -> service.upload(OWNER, List.of(file("big.jpg", "image/jpeg", bytes)), null));
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
	}

	@Test
	void uploadRejectsNoPhotosAndMoreThanMaxPhotos() {
		assertThrows(BadRequestException.class, () -> service.upload(OWNER, List.of(), null));
		List<MultipartFile> nine = new ArrayList<>();
		for (int i = 0; i < 9; i++) nine.add(file("p" + i + ".jpg", "image/jpeg", jpeg()));
		assertThrows(BadRequestException.class, () -> service.upload(OWNER, nine, null));
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
	}

	@Test
	void secondCorruptPhotoIsRejectedWithItsNumber() {
		var failure = assertThrows(BadRequestException.class, () -> service.upload(OWNER, List.of(
			file("ok.jpg", "image/jpeg", jpeg()),
			file("broken.jpg", "image/jpeg", "not an image".getBytes())), null));
		assertTrue(failure.getMessage().contains("фото 2"), failure.getMessage());
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
		verify(figures, never()).save(any());
	}

	@Test
	void storageFailureCreatesNoDatabaseRecords() {
		byte[] bytes = jpeg();
		doThrow(new StorageException("bucket unavailable", new RuntimeException("boom")))
			.when(storage).put(anyString(), any(), anyLong(), any());
		assertThrows(StorageException.class, () -> service.upload(OWNER,
			List.of(file("photo.jpg", "image/jpeg", bytes)), null));
		verify(figures, never()).save(any());
		verify(photos, never()).save(any());
		verify(jobs, never()).save(any());
	}

	@Test
	void storageFailureOnSecondPhotoRemovesAlreadyStoredFirstPhoto() {
		doThrow(new StorageException("bucket unavailable", new RuntimeException("boom")))
			.when(storage).put(argThat(key -> key.endsWith("/photos/2.jpg")), any(), anyLong(), any());
		assertThrows(StorageException.class, () -> service.upload(OWNER, List.of(
			file("first.jpg", "image/jpeg", jpeg()),
			file("second.jpg", "image/jpeg", jpeg())), null));
		verify(storage).delete(argThat(key -> key.endsWith("/photos/1.jpg")));
		verify(figures, never()).save(any());
		verify(photos, never()).save(any());
	}

	@Test
	void databaseFailureRemovesEveryStoredObject() {
		doThrow(new RuntimeException("db down")).when(figures).save(any());
		assertThrows(RuntimeException.class, () -> service.upload(OWNER, List.of(
			file("first.jpg", "image/jpeg", jpeg()),
			file("second.jpg", "image/jpeg", jpeg())), null));
		verify(storage).delete(argThat(key -> key.endsWith("/photos/1.jpg")));
		verify(storage).delete(argThat(key -> key.endsWith("/photos/2.jpg")));
	}

	@Test
	void uploadStoresRequestedQualityPreset() throws Exception {
		var result = service.upload(OWNER, List.of(file("photo.jpg", "image/jpeg", jpeg())), "high");
		assertEquals("high", result.quality());
		var jobCaptor = ArgumentCaptor.forClass(GenerationJobEntity.class);
		verify(jobs).save(jobCaptor.capture());
		assertEquals("high", jobCaptor.getValue().getQuality());
	}

	@Test
	void uploadParsesQualityCaseInsensitively() throws Exception {
		var result = service.upload(OWNER, List.of(file("photo.jpg", "image/jpeg", jpeg())), "MAX");
		assertEquals("max", result.quality());
		var jobCaptor = ArgumentCaptor.forClass(GenerationJobEntity.class);
		verify(jobs).save(jobCaptor.capture());
		assertEquals("max", jobCaptor.getValue().getQuality());
	}

	@Test
	void uploadDefaultsQualityToAuto() throws Exception {
		var result = service.upload(OWNER, List.of(file("photo.jpg", "image/jpeg", jpeg())), null);
		assertEquals("auto", result.quality());
		var jobCaptor = ArgumentCaptor.forClass(GenerationJobEntity.class);
		verify(jobs).save(jobCaptor.capture());
		assertEquals("auto", jobCaptor.getValue().getQuality());
	}

	@Test
	void uploadRejectsUnknownQualityWithoutStoringAnything() {
		var failure = assertThrows(BadRequestException.class, () -> service.upload(OWNER,
			List.of(file("photo.jpg", "image/jpeg", jpeg())), "ultra"));
		assertTrue(failure.getMessage().contains("auto, fast, standard, high, max"), failure.getMessage());
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
		verify(figures, never()).save(any());
		verify(photos, never()).save(any());
		verify(jobs, never()).save(any());
	}

	private MockMultipartFile file(String name, String contentType, byte[] bytes) {
		return new MockMultipartFile("files", name, contentType, bytes);
	}

	static byte[] jpeg() {
		try {
			BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
			Graphics2D graphics = image.createGraphics();
			graphics.setColor(Color.WHITE);
			graphics.fillRect(0, 0, 32, 32);
			graphics.dispose();
			ByteArrayOutputStream output = new ByteArrayOutputStream();
			assertTrue(ImageIO.write(image, "jpg", output));
			return output.toByteArray();
		} catch (Exception failure) {
			throw new IllegalStateException(failure);
		}
	}

	static byte[] png() {
		try {
			BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
			ByteArrayOutputStream output = new ByteArrayOutputStream();
			assertTrue(ImageIO.write(image, "png", output));
			return output.toByteArray();
		} catch (Exception failure) {
			throw new IllegalStateException(failure);
		}
	}
}
