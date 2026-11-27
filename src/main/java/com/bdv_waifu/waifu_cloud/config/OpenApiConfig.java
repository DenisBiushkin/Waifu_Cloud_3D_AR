package com.bdv_waifu.waifu_cloud.config;

import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.*;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.List;

@Configuration
public class OpenApiConfig {
	@Bean
	OpenAPI openAPI(KeycloakProperties keycloak, BackendProperties backend) {
		String oidc = keycloak.issuerUri() + "/protocol/openid-connect";
		var scheme = new SecurityScheme().type(SecurityScheme.Type.OAUTH2).flows(new OAuthFlows()
			.authorizationCode(new OAuthFlow().authorizationUrl(oidc + "/auth").tokenUrl(oidc + "/token")
				.scopes(new Scopes().addString("openid", "OpenID Connect"))));
		return new OpenAPI().info(new Info().title("Waifu Cloud API").version("v1"))
			.servers(List.of(new Server().url(backend.url().toString())))
			.components(new Components().addSecuritySchemes("keycloak", scheme));
	}
}
