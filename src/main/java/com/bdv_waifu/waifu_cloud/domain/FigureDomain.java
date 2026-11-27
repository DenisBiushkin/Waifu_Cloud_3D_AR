package com.bdv_waifu.waifu_cloud.domain;

import java.time.Instant;
import java.util.UUID;

public record FigureDomain(UUID id, UUID userId, String originalKey, String modelKey,
	String modelContentType, boolean mock, Instant createdAt, Instant updatedAt) { }
