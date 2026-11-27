package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "Текущее состояние задания генерации")
public record JobStatusDto(
	@Schema(description = "Идентификатор задания") UUID jobId,
	@Schema(description = "QUEUED, RUNNING, DONE или FAILED") String status,
	@Schema(description = "Номер текущей попытки") int attempt,
	@Schema(description = "Текст ошибки, если задание завершилось неудачей") String errorMessage,
	@Schema(description = "Было ли задание обработано в mock-режиме") boolean mock) { }
