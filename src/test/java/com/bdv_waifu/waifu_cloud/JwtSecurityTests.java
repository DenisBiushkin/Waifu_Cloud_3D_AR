package com.bdv_waifu.waifu_cloud;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(JwtSecurityTests.Keys.class)
class JwtSecurityTests {
	private static final String ISSUER = "http://localhost:8180/realms/waifu";
	private static final RSAKey KEY = key();
	@Autowired MockMvc mvc;

	@TestConfiguration
	static class Keys {
		@Bean @Primary JwtDecoder testDecoder(OAuth2TokenValidator<Jwt> validator) throws Exception {
			var decoder = NimbusJwtDecoder.withPublicKey(KEY.toRSAPublicKey()).build();
			decoder.setJwtValidator(validator);
			return decoder;
		}
	}

	@Test void validSignedTokenReturnsProfileWithoutCreatingHttpSession() throws Exception {
		String token = token(KEY, ISSUER, "waifu-api", Instant.now().plusSeconds(300), true);
		var result = mvc.perform(get("/api/me").header("Authorization", "Bearer " + token))
			.andExpect(status().isOk()).andExpect(jsonPath("$.username").value("demo"))
			.andExpect(jsonPath("$.id").isNotEmpty()).andExpect(jsonPath("$.passwordHash").doesNotExist())
			.andExpect(header().doesNotExist("Set-Cookie")).andReturn();
		assertNull(result.getRequest().getSession(false));
		// No cookie-based authentication: the next request must carry a token too.
		mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
	}

	@Test void expiredTokenIsRejected() throws Exception {
		assertRejected(token(KEY, ISSUER, "waifu-api", Instant.now().minusSeconds(120), true));
	}
	@Test void wrongAudienceAndIssuerAreRejected() throws Exception {
		assertRejected(token(KEY, ISSUER, "another-api", Instant.now().plusSeconds(300), true));
		assertRejected(token(KEY, "http://foreign-issuer/realms/waifu", "waifu-api", Instant.now().plusSeconds(300), true));
	}
	@Test void forgedSignatureAndMissingExpirationAreRejected() throws Exception {
		assertRejected(token(key(), ISSUER, "waifu-api", Instant.now().plusSeconds(300), true));
		assertRejected(token(KEY, ISSUER, "waifu-api", null, true));
	}
	@Test void validTokenWithoutRequiredRoleIsForbidden() throws Exception {
		mvc.perform(get("/api/me").header("Authorization", "Bearer " + token(KEY, ISSUER, "waifu-api", Instant.now().plusSeconds(300), false)))
			.andExpect(status().isForbidden());
	}
	@Test void internalWorkerApiAcceptsOnlyWorkerRole() throws Exception {
		mvc.perform(post("/internal/jobs/claim")).andExpect(status().isUnauthorized());
		mvc.perform(post("/internal/jobs/claim").header("Authorization",
			"Bearer " + token(KEY, ISSUER, "waifu-api", Instant.now().plusSeconds(300), List.of("user"))))
			.andExpect(status().isForbidden());
		// A valid worker token passes the security filter: the queue answers 200 with a job
		// or 404 when empty (shared H2 may contain jobs left by other tests).
		mvc.perform(post("/internal/jobs/claim").header("Authorization",
			"Bearer " + token(KEY, ISSUER, "waifu-api", Instant.now().plusSeconds(300), List.of("worker"))))
			.andExpect(result -> {
				int status = result.getResponse().getStatus();
				assertTrue(status == 200 || status == 404, "expected 200 or 404, got " + status);
			});
	}
	@Test void publicShareRoutesDoNotRequireAuthentication() throws Exception {
		mvc.perform(get("/f/nonexistent-share-token")).andExpect(status().isNotFound());
		mvc.perform(get("/f/nonexistent-share-token/qr.png")).andExpect(status().isNotFound());
		mvc.perform(get("/f/nonexistent-share-token/model.glb")).andExpect(status().isNotFound());
	}
	@Test void configurationAndOpenApiArePublicAndContainNoCredentials() throws Exception {
		mvc.perform(get("/api/auth/config")).andExpect(status().isOk())
			.andExpect(jsonPath("$.clientId").value("waifu-web"))
			.andExpect(jsonPath("$.backendUrl").value("http://localhost:8080"))
			.andExpect(jsonPath("$.secretKey").doesNotExist()).andExpect(jsonPath("$.clientSecret").doesNotExist());
		mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
			.andExpect(jsonPath("$.components.securitySchemes.keycloak.flows.authorizationCode").exists());
	}

	private void assertRejected(String token) throws Exception {
		mvc.perform(get("/api/me").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());
	}
	private static RSAKey key() {
		try { return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate(); }
		catch (JOSEException failure) { throw new IllegalStateException(failure); }
	}
	private static String token(RSAKey key, String issuer, String audience, Instant expires, boolean role) throws Exception {
		return token(key, issuer, audience, expires, role ? List.of("user") : List.of());
	}
	private static String token(RSAKey key, String issuer, String audience, Instant expires, List<String> roles) throws Exception {
		var claims = new JWTClaimsSet.Builder().issuer(issuer).audience(audience).subject("test-subject")
			.issueTime(Date.from(Instant.now().minusSeconds(180))).claim("preferred_username", "demo")
			.claim("realm_access", Map.of("roles", roles));
		if (expires != null) claims.expirationTime(Date.from(expires));
		var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims.build());
		jwt.sign(new RSASSASigner(key));
		return jwt.serialize();
	}
}
