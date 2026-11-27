package com.bdv_waifu.waifu_cloud.controller.api;

import com.bdv_waifu.waifu_cloud.dto.FigureDto;
import com.bdv_waifu.waifu_cloud.dto.FigureUploadDto;
import com.bdv_waifu.waifu_cloud.mapper.JwtUserMapper;
import com.bdv_waifu.waifu_cloud.service.FigureService;
import com.bdv_waifu.waifu_cloud.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/figures")
@SecurityRequirement(name = "keycloak")
public class FiguresController {
	private final FigureService figures;
	private final UserService users;
	private final JwtUserMapper identities;

	@Operation(summary = "Загрузить фотографию", description = "JPEG или PNG до 10 МиБ; создаёт фигурку и задание генерации")
	@ApiResponse(responseCode = "202", description = "Фигурка и задание созданы, статус QUEUED")
	@ApiResponse(responseCode = "400", description = "Файл не является читаемым изображением JPEG/PNG")
	@ApiResponse(responseCode = "413", description = "Файл превышает допустимый размер")
	@PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.ACCEPTED)
	public FigureUploadDto upload(@AuthenticationPrincipal Jwt jwt, @RequestParam("file") MultipartFile file) {
		return figures.upload(userId(jwt), file);
	}

	@Operation(summary = "Список фигурок владельца", description = "Статус фигурки совпадает со статусом её задания")
	@ApiResponse(responseCode = "200", description = "Фигурки владельца, новые первыми")
	@GetMapping
	public List<FigureDto> list(@AuthenticationPrincipal Jwt jwt) {
		return figures.list(userId(jwt));
	}

	@Operation(summary = "Скачать готовую модель", description = "GLB только для владельца и только после генерации")
	@ApiResponse(responseCode = "200", description = "Байты GLB, Content-Type model/gltf-binary")
	@ApiResponse(responseCode = "404", description = "Фигура или модель не найдены")
	@GetMapping("/{figureId}/model.glb")
	public ResponseEntity<Resource> model(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID figureId) {
		var object = figures.openModel(userId(jwt), figureId);
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(object.contentType()))
			.contentLength(object.size())
			.body(new InputStreamResource(object.content()));
	}

	private UUID userId(Jwt jwt) {
		return users.resolve(identities.toDomain(jwt)).id();
	}
}
