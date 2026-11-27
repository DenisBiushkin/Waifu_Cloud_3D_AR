package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.config.BackendProperties;
import com.bdv_waifu.waifu_cloud.config.FiguresProperties;
import com.bdv_waifu.waifu_cloud.config.JobsProperties;
import com.bdv_waifu.waifu_cloud.domain.JobStatus;
import com.bdv_waifu.waifu_cloud.domain.StorageException;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.exception.BadRequestException;
import com.bdv_waifu.waifu_cloud.exception.PayloadTooLargeException;
import com.bdv_waifu.waifu_cloud.mapper.FigureMapperImpl;
import com.bdv_waifu.waifu_cloud.mapper.JobMapperImpl;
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

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FigureServiceTests {
	private static final UUID OWNER = UUID.randomUUID();
	private FigureRepository figures;
	private GenerationJobRepository jobs;
	private ShareLinkRepository shares;
	private ObjectStorage storage;
	private FigureService service;

	@BeforeEach
	void setUp() {
		figures = mock(FigureRepository.class);
		jobs = mock(GenerationJobRepository.class);
		shares = mock(ShareLinkRepository.class);
		storage = mock(ObjectStorage.class);
		service = new FigureService(figures, jobs, shares, storage, new FigureMapperImpl(), new JobMapperImpl(),
			new FiguresProperties(1024), new JobsProperties(60, 3, 30000),
			new BackendProperties(URI.create("http://localhost:8080")), mock(PlatformTransactionManager.class));
	}

	@Test
	void uploadAcceptsJpegAndQueuesOneJob() throws Exception {
		byte[] bytes = jpeg();
		var result = service.upload(OWNER, file("photo.jpg", "image/jpeg", bytes));

		assertEquals(JobStatus.QUEUED.name(), result.status());
		assertNotNull(result.figureId());
		assertNotNull(result.jobId());
		verify(storage).put(argThat(key -> key.startsWith("users/" + OWNER + "/figures/")
			&& key.endsWith("/original.jpg")), any(InputStream.class), eq((long) bytes.length), eq("image/jpeg"));
		var figureCaptor = ArgumentCaptor.forClass(FigureEntity.class);
		var jobCaptor = ArgumentCaptor.forClass(GenerationJobEntity.class);
		verify(figures).save(figureCaptor.capture());
		verify(jobs).save(jobCaptor.capture());
		FigureEntity figure = figureCaptor.getValue();
		GenerationJobEntity job = jobCaptor.getValue();
		assertEquals(result.figureId(), figure.getId());
		assertEquals(OWNER, figure.getUserId());
		assertEquals(result.jobId(), job.getId());
		assertEquals(figure.getId(), job.getFigureId());
		assertEquals(JobStatus.QUEUED, job.getStatus());
		assertEquals(0, job.getAttempt());
		assertEquals(3, job.getMaxAttempts());
	}

	@Test
	void uploadAcceptsPngWithPngContentType() throws Exception {
		byte[] bytes = png();
		var result = service.upload(OWNER, file("photo.png", "image/png", bytes));
		assertEquals(JobStatus.QUEUED.name(), result.status());
		verify(storage).put(argThat(key -> key.endsWith("/original.png")),
			any(InputStream.class), eq((long) bytes.length), eq("image/png"));
	}

	@Test
	void uploadRejectsContentWithoutJpegOrPngMagicBytes() {
		byte[] bytes = "not an image at all, just plain text".getBytes();
		assertThrows(BadRequestException.class, () -> service.upload(OWNER, file("x.jpg", "image/jpeg", bytes)));
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
		verify(figures, never()).save(any());
	}

	@Test
	void uploadRejectsFakeMagicBytesThatImageIoCannotDecode() {
		byte[] bytes = new byte[128];
		bytes[0] = (byte) 0xFF; bytes[1] = (byte) 0xD8; bytes[2] = (byte) 0xFF;
		for (int i = 3; i < bytes.length; i++) bytes[i] = 0x7F;
		assertThrows(BadRequestException.class, () -> service.upload(OWNER, file("fake.jpg", "image/jpeg", bytes)));
		verify(figures, never()).save(any());
	}

	@Test
	void uploadRejectsEmptyFile() {
		assertThrows(BadRequestException.class,
			() -> service.upload(OWNER, file("empty.jpg", "image/jpeg", new byte[0])));
	}

	@Test
	void uploadRejectsFileAboveConfiguredLimit() {
		byte[] bytes = new byte[2048];
		assertThrows(PayloadTooLargeException.class,
			() -> service.upload(OWNER, file("big.jpg", "image/jpeg", bytes)));
		verify(storage, never()).put(anyString(), any(), anyLong(), any());
	}

	@Test
	void storageFailureCreatesNoDatabaseRecords() {
		byte[] bytes = jpeg();
		doThrow(new StorageException("bucket unavailable", new RuntimeException("boom")))
			.when(storage).put(anyString(), any(), anyLong(), any());
		assertThrows(StorageException.class, () -> service.upload(OWNER, file("photo.jpg", "image/jpeg", bytes)));
		verify(figures, never()).save(any());
		verify(jobs, never()).save(any());
	}

	private MockMultipartFile file(String name, String contentType, byte[] bytes) {
		return new MockMultipartFile("file", name, contentType, bytes);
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
