package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Одно из фото фигурки, передаваемое воркеру")
public record PhotoRefDto(
	@Schema(description = "Порядковый номер фото, начиная с 1") int ordinal,
	@Schema(description = "Относительный URL байтов фото") String sourceUrl) { }
