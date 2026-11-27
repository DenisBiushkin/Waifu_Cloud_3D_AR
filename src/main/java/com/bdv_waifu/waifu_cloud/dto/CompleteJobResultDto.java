package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Итоговый статус задания после complete/fail")
public record CompleteJobResultDto(
	@Schema(description = "Статус после операции: DONE или FAILED") String status,
	@Schema(description = "Порядковый номер выбранного кадра; null, если модель не сохранена") Integer selectedOrdinal) { }
