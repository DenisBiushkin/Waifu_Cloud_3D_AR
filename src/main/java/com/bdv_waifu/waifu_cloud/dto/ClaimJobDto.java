package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

@Schema(description = "Захваченное воркером задание с временной арендой (lease)")
public record ClaimJobDto(
	@Schema(description = "Идентификатор задания") UUID jobId,
	@Schema(description = "Идентификатор фигурки") UUID figureId,
	@Schema(description = "Выбранное качество реконструкции", allowableValues = {"auto", "fast", "standard", "high", "max"})
	String quality,
	@Schema(description = "Номер попытки после захвата") int attempt,
	@Schema(description = "Токен аренды; требуется во всех последующих вызовах") UUID leaseToken,
	@Schema(description = "Срок аренды в секундах") long leaseSeconds,
	@Deprecated
	@Schema(description = "Устаревшее поле для совместимости: относительный URL первого фото", deprecated = true)
	String sourceUrl,
	@Schema(description = "Все фото фигурки, упорядочены по ordinal") List<PhotoRefDto> photos) { }
