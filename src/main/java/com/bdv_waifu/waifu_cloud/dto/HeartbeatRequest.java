package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "Продление аренды задания")
public record HeartbeatRequest(
	@Schema(description = "Токен аренды, выданный при захвате") UUID leaseToken) { }
