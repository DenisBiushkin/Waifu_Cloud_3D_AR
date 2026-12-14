package com.bdv_waifu.waifu_cloud.domain;

import java.time.Instant;
import java.util.UUID;

public record GenerationJobDomain(UUID id, UUID figureId, JobStatus status, Quality quality, int attempt,
	int maxAttempts, UUID leaseToken, Instant leaseExpiresAt, Instant heartbeatAt, String errorMessage,
	Instant createdAt, Instant updatedAt) { }
