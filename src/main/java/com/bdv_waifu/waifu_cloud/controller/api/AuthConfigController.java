package com.bdv_waifu.waifu_cloud.controller.api;

import com.bdv_waifu.waifu_cloud.config.BackendProperties;
import com.bdv_waifu.waifu_cloud.config.KeycloakProperties;
import com.bdv_waifu.waifu_cloud.dto.AuthConfigDto;
import com.bdv_waifu.waifu_cloud.mapper.AuthConfigMapper;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
@RestController
public class AuthConfigController {
	private final KeycloakProperties keycloak;
	private final BackendProperties backend;
	private final AuthConfigMapper mapper;

	@Operation(summary = "Публичная конфигурация входа через Keycloak", description = "Не содержит client secret или ключей MinIO")
	@GetMapping("/api/auth/config")
	public AuthConfigDto config() { return mapper.toDto(keycloak, backend); }
}
