package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "Захваченное воркером задание с временной арендой (lease)")
public record ClaimJobDto(
	@Schema(description = "Идентификатор задания") UUID jobId,
	@Schema(description = "Идентификатор фигурки") UUID figureId,
	@Schema(description = "Номер попытки после захвата") int attempt,
	@Schema(description = "Токен аренды; требуется во всех последующих вызовах") UUID leaseToken,
	@Schema(description = "Срок аренды в секундах") long leaseSeconds,
	@Schema(description = "Относительный URL исходного изображения") String sourceUrl) { }
