package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Новый срок аренды после heartbeat")
public record HeartbeatResponse(
	@Schema(description = "Срок аренды в секундах с момента запроса") long leaseSeconds) { }
