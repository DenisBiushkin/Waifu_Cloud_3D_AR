package com.bdv_waifu.waifu_cloud.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "Профиль владельца, связанный с подтверждённой личностью Keycloak")
public record UserDto(@Schema(description = "Внутренний идентификатор владельца") UUID id, String username, String displayName) { }
