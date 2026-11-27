package com.bdv_waifu.waifu_cloud.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import java.net.URI;

@Validated
@ConfigurationProperties("app.minio")
public record MinioProperties(@NotNull URI endpoint, @NotBlank String accessKey,
	@NotBlank String secretKey, @NotBlank String bucket, @NotBlank String region) {
	@Override public String toString() { return "MinioProperties[endpoint=" + endpoint + ", bucket=" + bucket + "]"; }
}
