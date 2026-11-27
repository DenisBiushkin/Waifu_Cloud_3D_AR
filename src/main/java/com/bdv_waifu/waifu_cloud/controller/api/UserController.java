package com.bdv_waifu.waifu_cloud.controller.api;

import com.bdv_waifu.waifu_cloud.dto.UserDto;
import com.bdv_waifu.waifu_cloud.mapper.JwtUserMapper;
import com.bdv_waifu.waifu_cloud.mapper.UserMapper;
import com.bdv_waifu.waifu_cloud.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
@RestController
@SecurityRequirement(name = "keycloak")
public class UserController {
	private final UserService users;
	private final UserMapper mapper;
	private final JwtUserMapper identities;

	@Operation(summary = "Текущий пользователь", description = "Профиль связывается с issuer + subject проверенного JWT")
	@ApiResponse(responseCode = "200", description = "Профиль владельца")
	@ApiResponse(responseCode = "401", description = "Токен отсутствует, недействителен или истёк")
	@ApiResponse(responseCode = "403", description = "Необходимая роль отсутствует")
	@GetMapping("/api/me")
	public UserDto me(@AuthenticationPrincipal Jwt jwt) { return mapper.toDto(users.resolve(identities.toDomain(jwt))); }
}
