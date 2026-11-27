package com.bdv_waifu.waifu_cloud.mapper;

import com.bdv_waifu.waifu_cloud.domain.UserDomain;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.springframework.security.oauth2.jwt.Jwt;

@Mapper(config = MappingConfig.class)
public interface JwtUserMapper {
	@Mapping(target = "id", expression = "java(java.util.UUID.randomUUID())")
	@Mapping(target = "issuer", expression = "java(jwt.getIssuer().toString())")
	@Mapping(target = "subject", expression = "java(jwt.getSubject())")
	@Mapping(target = "username", expression = "java(claimOr(jwt, \"preferred_username\", jwt.getSubject()))")
	@Mapping(target = "displayName", expression = "java(claimOr(jwt, \"name\", claimOr(jwt, \"preferred_username\", jwt.getSubject())))")
	@Mapping(target = "createdAt", expression = "java(java.time.Instant.now())")
	UserDomain toDomain(Jwt jwt);

	default String claimOr(Jwt jwt, String name, String fallback) {
		String value = jwt.getClaimAsString(name);
		return value == null || value.isBlank() ? fallback : value;
	}
}
