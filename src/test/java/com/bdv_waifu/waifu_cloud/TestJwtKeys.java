package com.bdv_waifu.waifu_cloud;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Locally signed RS256 tokens and the matching test JWT decoder, shared by web tests. */
public final class TestJwtKeys {
	public static final String ISSUER = "http://localhost:8180/realms/waifu";
	public static final String AUDIENCE = "waifu-api";
	public static final RSAKey KEY = key();

	private TestJwtKeys() { }

	public static String token(List<String> roles) {
		try {
			var claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience(AUDIENCE).subject("test-subject")
				.issueTime(Date.from(Instant.now().minusSeconds(180)))
				.expirationTime(Date.from(Instant.now().plusSeconds(300)))
				.claim("preferred_username", "demo").claim("realm_access", Map.of("roles", roles)).build();
			var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
			jwt.sign(new RSASSASigner(KEY));
			return jwt.serialize();
		} catch (Exception failure) {
			throw new IllegalStateException(failure);
		}
	}

	public static String userToken() { return token(List.of("user")); }
	public static String workerToken() { return token(List.of("worker")); }

	private static RSAKey key() {
		try {
			return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
		} catch (JOSEException failure) {
			throw new IllegalStateException(failure);
		}
	}

	@TestConfiguration
	public static class Decoder {
		@Bean @Primary JwtDecoder testDecoder(OAuth2TokenValidator<Jwt> validator) throws Exception {
			var decoder = NimbusJwtDecoder.withPublicKey(KEY.toRSAPublicKey()).build();
			decoder.setJwtValidator(validator);
			return decoder;
		}
	}
}
