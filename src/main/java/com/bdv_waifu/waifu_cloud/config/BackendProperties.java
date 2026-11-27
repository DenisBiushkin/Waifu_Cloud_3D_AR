package com.bdv_waifu.waifu_cloud.config;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import java.net.URI;

@Validated
@ConfigurationProperties("app.backend")
public record BackendProperties(@NotNull URI url) { }
