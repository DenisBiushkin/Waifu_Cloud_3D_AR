package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Фигурка владельца в списке; статус совпадает со статусом её задания")
public record FigureDto(
	@Schema(description = "Идентификатор фигурки") UUID figureId,
	@Schema(description = "Статус задания: QUEUED, RUNNING, DONE или FAILED") String status,
	@Schema(description = "Выбранное качество реконструкции задания", allowableValues = {"auto", "fast", "standard", "high", "max"})
	String quality,
	@Schema(description = "Готова ли 3D-модель") boolean hasModel,
	@Schema(description = "Сгенерирована ли модель в mock-режиме") boolean mock,
	@Schema(description = "Токен публичной ссылки, если она создана") String shareToken,
	@Schema(description = "Публичный URL ссылки, если она создана") String shareUrl,
	@Schema(description = "Время создания, ISO-8601") Instant createdAt,
	@Schema(description = "Число загруженных фото") int photoCount,
	@Schema(description = "Порядковый номер выбранного кадра (1-based) или null, пока кадр не выбран") Integer selectedOrdinal) { }
