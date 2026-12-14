package com.bdv_waifu.waifu_cloud.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.jobs")
public record JobsProperties(@Positive int leaseSeconds, @Positive int maxAttempts,
	@Positive long requeueDelayMs) { }
