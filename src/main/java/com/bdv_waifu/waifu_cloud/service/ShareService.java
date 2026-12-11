package com.bdv_waifu.waifu_cloud.service;

import com.bdv_waifu.waifu_cloud.domain.ShareViewDomain;
import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import com.bdv_waifu.waifu_cloud.dto.ShareLinkDto;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.ShareLinkEntity;
import com.bdv_waifu.waifu_cloud.exception.ConflictException;
import com.bdv_waifu.waifu_cloud.exception.NotFoundException;
import com.bdv_waifu.waifu_cloud.repository.FigureRepository;
import com.bdv_waifu.waifu_cloud.repository.ShareLinkRepository;
import com.bdv_waifu.waifu_cloud.storage.ObjectStorage;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ShareService {
	private static final int QR_SIZE = 512;

	private final FigureRepository figures;
	private final ShareLinkRepository shares;
	private final ObjectStorage storage;
	private final PublicUrlService publicUrls;
	private final SecureRandom random = new SecureRandom();
	/** QR codes are deterministic per public URL + token and small; cache them in memory. */
	private final Map<String, byte[]> qrCache = new ConcurrentHashMap<>();

	public ShareService(FigureRepository figures, ShareLinkRepository shares, ObjectStorage storage,
		PublicUrlService publicUrls) {
		this.figures = figures; this.shares = shares; this.storage = storage; this.publicUrls = publicUrls;
	}

	/** Idempotent: returns the existing link when one is already created. */
	@Transactional
	public ShareLinkDto createOrReuse(UUID userId, UUID figureId) {
		FigureEntity figure = figures.findByIdAndUserId(figureId, userId)
			.orElseThrow(() -> new NotFoundException("Фигура не найдена"));
		if (figure.getModelKey() == null) throw new ConflictException("Модель ещё не готова");
		return shares.findFirstByFigureId(figureId).map(this::toDto)
			.orElseGet(() -> {
				ShareLinkEntity link = new ShareLinkEntity();
				link.setId(UUID.randomUUID());
				link.setFigureId(figureId);
				link.setToken(randomToken());
				link.setCreatedAt(java.time.Instant.now());
				return toDto(shares.save(link));
			});
	}

	public ShareViewDomain resolve(String token) {
		ShareLinkEntity link = shares.findByToken(token)
			.orElseThrow(() -> new NotFoundException("Ссылка не найдена"));
		FigureEntity figure = figures.findById(link.getFigureId())
			.orElseThrow(() -> new NotFoundException("Ссылка не найдена"));
		// Figures have no separate name yet; the contract allows figureName to be absent.
		return new ShareViewDomain(figure.getId(), link.getToken(), figure.getModelKey(), figure.isMock(), null);
	}

	public byte[] qrPng(String token) {
		return qrPng(token, null);
	}

	public byte[] qrPng(String token, Integer heightCm) {
		ShareViewDomain view = resolve(token);
		String base = publicUrls.baseUrl();
		String suffix = heightCm == null ? "" : "?heightCm=" + ArModelService.heightCm(heightCm.toString());
		return qrCache.computeIfAbsent(base + "|" + view.token() + suffix,
			key -> renderQr(base + "/f/" + view.token() + suffix));
	}

	public StoredObjectDomain openModel(String token) {
		ShareViewDomain view = resolve(token);
		if (view.modelKey() == null) throw new NotFoundException("Модель ещё не готова");
		return storage.open(view.modelKey());
	}

	private ShareLinkDto toDto(ShareLinkEntity link) {
		return new ShareLinkDto(link.getToken(), publicUrls.baseUrl() + "/f/" + link.getToken());
	}

	private String randomToken() {
		byte[] bytes = new byte[32];
		random.nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}

	private byte[] renderQr(String content) {
		try {
			var matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, QR_SIZE, QR_SIZE,
				Map.of(EncodeHintType.MARGIN, 1, EncodeHintType.CHARACTER_SET, "UTF-8"));
			var output = new ByteArrayOutputStream();
			ImageIO.write(MatrixToImageWriter.toBufferedImage(matrix), "png", output);
			return output.toByteArray();
		} catch (IOException | com.google.zxing.WriterException failure) {
			throw new IllegalStateException("QR-код не сформирован", failure);
		}
	}
}
