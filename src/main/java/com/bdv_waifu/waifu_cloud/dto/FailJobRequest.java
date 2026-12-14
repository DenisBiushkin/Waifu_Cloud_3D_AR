package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "Сообщение воркера о неудаче задания")
public record FailJobRequest(
	@Schema(description = "Токен аренды, выданный при захвате") UUID leaseToken,
	@Schema(description = "Причина ошибки") String errorMessage) { }
