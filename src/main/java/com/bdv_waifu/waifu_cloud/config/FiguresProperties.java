package com.bdv_waifu.waifu_cloud.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.figures")
public record FiguresProperties(@Positive long maxUploadBytes, @Positive int maxPhotos) { }
