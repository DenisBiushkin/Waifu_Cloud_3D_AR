package com.bdv_waifu.waifu_cloud.mapper;

import com.bdv_waifu.waifu_cloud.config.BackendProperties;
import com.bdv_waifu.waifu_cloud.config.KeycloakProperties;
import com.bdv_waifu.waifu_cloud.dto.AuthConfigDto;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import java.net.URI;

@Mapper(config = MappingConfig.class)
public interface AuthConfigMapper {
	@Mapping(target = "issuerUri", source = "keycloak.issuerUri")
	@Mapping(target = "clientId", source = "keycloak.clientId")
	@Mapping(target = "backendUrl", source = "backend.url")
	AuthConfigDto toDto(KeycloakProperties keycloak, BackendProperties backend);

	default String toString(URI value) { return value == null ? null : value.toString(); }
}
