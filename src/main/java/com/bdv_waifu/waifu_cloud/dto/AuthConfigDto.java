package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Публичная конфигурация SPA, без секретов")
public record AuthConfigDto(String issuerUri, String clientId, String backendUrl) { }
