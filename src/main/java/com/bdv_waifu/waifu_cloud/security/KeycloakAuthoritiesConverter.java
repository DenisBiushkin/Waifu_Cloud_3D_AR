package com.bdv_waifu.waifu_cloud.security;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;

public final class KeycloakAuthoritiesConverter implements Converter<Jwt, Collection<GrantedAuthority>> {
	@Override public Collection<GrantedAuthority> convert(Jwt jwt) {
		var authorities = new LinkedHashSet<GrantedAuthority>(new JwtGrantedAuthoritiesConverter().convert(jwt));
		if (jwt.getClaim("realm_access") instanceof Map<?, ?> access && access.get("roles") instanceof Collection<?> roles) {
			for (Object role : roles) if (role instanceof String name && !name.isBlank()) {
				authorities.add(new SimpleGrantedAuthority("ROLE_" + name));
			}
		}
		return authorities;
	}
}
