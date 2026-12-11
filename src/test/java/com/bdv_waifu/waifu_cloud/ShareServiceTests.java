package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.ShareLinkEntity;
import com.bdv_waifu.waifu_cloud.exception.ConflictException;
import com.bdv_waifu.waifu_cloud.exception.NotFoundException;
import com.bdv_waifu.waifu_cloud.repository.FigureRepository;
import com.bdv_waifu.waifu_cloud.repository.ShareLinkRepository;
import com.bdv_waifu.waifu_cloud.service.PublicUrlService;
import com.bdv_waifu.waifu_cloud.service.ShareService;
import com.bdv_waifu.waifu_cloud.storage.ObjectStorage;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ShareServiceTests {
	private static final UUID FIGURE_ID = UUID.randomUUID();
	private static final UUID OWNER = UUID.randomUUID();
	private FigureRepository figures;
	private ShareLinkRepository shares;
	private ShareService service;
	private FigureEntity readyFigure;

	@BeforeEach
	void setUp() {
		figures = mock(FigureRepository.class);
		shares = mock(ShareLinkRepository.class);
		service = new ShareService(figures, shares, mock(ObjectStorage.class),
			new PublicUrlService(URI.create("http://localhost:8080"), ""));
		readyFigure = new FigureEntity();
		readyFigure.setId(FIGURE_ID);
		readyFigure.setUserId(OWNER);
		readyFigure.setOriginalKey("users/" + OWNER + "/figures/" + FIGURE_ID + "/original.jpg");
		readyFigure.setModelKey("users/" + OWNER + "/figures/" + FIGURE_ID + "/model.glb");
		readyFigure.setMock(false);
	}

	@Test
	void shareReusesExistingLinkWithoutCreatingAnother() {
		ShareLinkEntity existing = link("abc123");
		when(figures.findByIdAndUserId(FIGURE_ID, OWNER)).thenReturn(Optional.of(readyFigure));
		when(shares.findFirstByFigureId(FIGURE_ID)).thenReturn(Optional.of(existing));
		var result = service.createOrReuse(OWNER, FIGURE_ID);
		assertEquals("abc123", result.shareToken());
		assertEquals("http://localhost:8080/f/abc123", result.shareUrl());
		verify(shares, never()).save(any());
	}

	@Test
	void shareRefusesFigureWithoutModel() {
		FigureEntity pending = new FigureEntity();
		pending.setId(FIGURE_ID);
		pending.setUserId(OWNER);
		pending.setOriginalKey("users/" + OWNER + "/figures/" + FIGURE_ID + "/original.jpg");
		when(figures.findByIdAndUserId(FIGURE_ID, OWNER)).thenReturn(Optional.of(pending));
		assertThrows(ConflictException.class, () -> service.createOrReuse(OWNER, FIGURE_ID));
		verify(shares, never()).save(any());
	}

	@Test
	void shareRefusesForeignFigure() {
		when(figures.findByIdAndUserId(FIGURE_ID, OWNER)).thenReturn(Optional.empty());
		assertThrows(NotFoundException.class, () -> service.createOrReuse(OWNER, FIGURE_ID));
	}

	@Test
	void shareCreatesLinkWith64CharacterToken() {
		when(figures.findByIdAndUserId(FIGURE_ID, OWNER)).thenReturn(Optional.of(readyFigure));
		when(shares.findFirstByFigureId(FIGURE_ID)).thenReturn(Optional.empty());
		var captor = ArgumentCaptor.forClass(ShareLinkEntity.class);
		when(shares.save(captor.capture())).thenAnswer(invocation -> invocation.getArgument(0));
		var result = service.createOrReuse(OWNER, FIGURE_ID);
		String token = captor.getValue().getToken();
		assertEquals(64, token.length());
		assertTrue(token.matches("[0-9a-f]{64}"));
		assertEquals(token, result.shareToken());
		assertEquals("http://localhost:8080/f/" + token, result.shareUrl());
	}

	@Test
	void qrPngRoundTripsToTheShareUrl() throws Exception {
		when(shares.findByToken("abc123")).thenReturn(Optional.of(link("abc123")));
		when(figures.findById(FIGURE_ID)).thenReturn(Optional.of(readyFigure));
		byte[] png = service.qrPng("abc123");
		var image = ImageIO.read(new ByteArrayInputStream(png));
		assertNotNull(image);
		var bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image)));
		String decoded = new MultiFormatReader().decode(bitmap).getText();
		assertEquals("http://localhost:8080/f/abc123", decoded);
	}

	@Test
	void qrPreservesTheChosenHeightAndUsesASeparateCacheEntry() throws Exception {
		when(shares.findByToken("sized-token")).thenReturn(Optional.of(link("sized-token")));
		when(figures.findById(FIGURE_ID)).thenReturn(Optional.of(readyFigure));
		byte[] qr = service.qrPng("sized-token", 35);
		var image = ImageIO.read(new ByteArrayInputStream(qr));
		var bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image)));
		assertEquals("http://localhost:8080/f/sized-token?heightCm=35", new MultiFormatReader().decode(bitmap).getText());
		assertFalse(java.util.Arrays.equals(qr, service.qrPng("sized-token", 20)));
		assertThrows(com.bdv_waifu.waifu_cloud.exception.BadRequestException.class,
			() -> service.qrPng("sized-token", 0));
	}

	@Test
	void qrPngRefusesUnknownToken() {
		when(shares.findByToken("missing")).thenReturn(Optional.empty());
		assertThrows(NotFoundException.class, () -> service.qrPng("missing"));
	}

	@Test
	void resolveReturnsShareViewWithMockFlag() {
		readyFigure.setMock(true);
		when(shares.findByToken("abc123")).thenReturn(Optional.of(link("abc123")));
		when(figures.findById(FIGURE_ID)).thenReturn(Optional.of(readyFigure));
		var view = service.resolve("abc123");
		assertEquals("abc123", view.token());
		assertTrue(view.mock());
		assertEquals(readyFigure.getModelKey(), view.modelKey());
	}

	@Test
	void resolveRefusesUnknownToken() {
		when(shares.findByToken("missing")).thenReturn(Optional.empty());
		assertThrows(NotFoundException.class, () -> service.resolve("missing"));
	}

	private ShareLinkEntity link(String token) {
		ShareLinkEntity link = new ShareLinkEntity();
		link.setId(UUID.randomUUID());
		link.setFigureId(FIGURE_ID);
		link.setToken(token);
		link.setCreatedAt(java.time.Instant.now());
		return link;
	}
}
