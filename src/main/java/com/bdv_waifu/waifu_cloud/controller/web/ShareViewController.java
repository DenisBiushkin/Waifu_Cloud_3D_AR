package com.bdv_waifu.waifu_cloud.controller.web;

import com.bdv_waifu.waifu_cloud.service.ShareService;
import com.bdv_waifu.waifu_cloud.service.ArModelService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Duration;

/** Public share endpoints: the GLB model and the QR code of a shared figure. */
@RequiredArgsConstructor
@RestController
public class ShareViewController {
	private final ShareService shares;
	private final ArModelService arModels;

	@Operation(summary = "Публичная модель фигурки", description = "GLB по токену публичной ссылки. heightCm (5–100) задаёт высоту в сантиметрах и опору на поверхность, исходный файл не изменяется")
	@ApiResponse(responseCode = "200", description = "Байты GLB, Content-Type model/gltf-binary")
	@ApiResponse(responseCode = "404", description = "Ссылка или модель не найдены")
	@ApiResponse(responseCode = "400", description = "Некорректная высота или неподдерживаемая модель")
	@GetMapping("/f/{shareToken}/model.glb")
	public ResponseEntity<Resource> model(@PathVariable String shareToken,
		@RequestParam(value = "heightCm", required = false) String heightCm) {
		var object = arModels.prepare(shares.openModel(shareToken), heightCm);
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(object.contentType()))
			.contentLength(object.size())
			.body(new InputStreamResource(object.content()));
	}

	@Operation(summary = "QR-код публичной ссылки", description = "PNG с URL {backend}/f/{token}; необязательный heightCm сохраняет выбранную высоту 5–100 см")
	@ApiResponse(responseCode = "200", description = "PNG QR-кода, Content-Type image/png")
	@ApiResponse(responseCode = "404", description = "Ссылка не найдена")
	@GetMapping("/f/{shareToken}/qr.png")
	public ResponseEntity<byte[]> qr(@PathVariable String shareToken,
		@RequestParam(value = "heightCm", required = false) String heightCm) {
		return ResponseEntity.ok()
			.contentType(MediaType.IMAGE_PNG)
			.cacheControl(CacheControl.maxAge(Duration.ofHours(24)).cachePublic())
			.body(shares.qrPng(shareToken, heightCm == null ? null : ArModelService.heightCm(heightCm)));
	}
}
