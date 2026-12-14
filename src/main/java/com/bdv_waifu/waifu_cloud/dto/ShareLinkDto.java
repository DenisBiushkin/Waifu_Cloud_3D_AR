package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Публичная ссылка на готовую фигурку")
public record ShareLinkDto(
	@Schema(description = "Публичный токен ссылки") String shareToken,
	@Schema(description = "Полный публичный URL вида {backend}/f/{token}") String shareUrl) { }
