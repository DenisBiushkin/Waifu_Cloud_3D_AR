package com.bdv_waifu.waifu_cloud.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import java.net.URI;

@Validated
@ConfigurationProperties("app.keycloak")
public record KeycloakProperties(@NotNull URI issuerUri, @NotNull URI jwkSetUri,
	@NotBlank String clientId, @NotBlank String audience, @NotBlank String requiredRole) { }
