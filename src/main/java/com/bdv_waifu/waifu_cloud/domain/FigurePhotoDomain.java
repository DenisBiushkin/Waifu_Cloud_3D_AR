package com.bdv_waifu.waifu_cloud.domain;

import java.time.Instant;
import java.util.UUID;

public record FigurePhotoDomain(UUID id, UUID figureId, String s3Key, int ordinal, boolean selected,
	Instant createdAt) { }
