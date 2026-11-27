package com.bdv_waifu.waifu_cloud.controller.api;

import com.bdv_waifu.waifu_cloud.dto.ShareLinkDto;
import com.bdv_waifu.waifu_cloud.mapper.JwtUserMapper;
import com.bdv_waifu.waifu_cloud.service.ShareService;
import com.bdv_waifu.waifu_cloud.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/figures")
@SecurityRequirement(name = "keycloak")
public class ShareController {
	private final ShareService shares;
	private final UserService users;
	private final JwtUserMapper identities;

	@Operation(summary = "Создать или получить публичную ссылку", description = "Идемпотентно возвращает существующую ссылку")
	@ApiResponse(responseCode = "200", description = "Токен и публичный URL ссылки")
	@ApiResponse(responseCode = "404", description = "Фигура не найдена или принадлежит другому владельцу")
	@ApiResponse(responseCode = "409", description = "Модель ещё не готова")
	@PostMapping("/{figureId}/share")
	public ShareLinkDto share(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID figureId) {
		return shares.createOrReuse(users.resolve(identities.toDomain(jwt)).id(), figureId);
	}
}
