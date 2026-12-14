package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "Ответ на успешную загрузку фотографий: созданы фигурка и её задание")
public record FigureUploadDto(
	@Schema(description = "Идентификатор созданной фигурки") UUID figureId,
	@Schema(description = "Идентификатор задания генерации") UUID jobId,
	@Schema(description = "Начальный статус задания, всегда QUEUED") String status,
	@Schema(description = "Число принятых фото") int photoCount,
	@Schema(description = "Выбранное качество реконструкции", allowableValues = {"auto", "fast", "standard", "high", "max"})
	String quality) { }
