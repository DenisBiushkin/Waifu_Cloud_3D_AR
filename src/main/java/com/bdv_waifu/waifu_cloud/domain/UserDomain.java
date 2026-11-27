package com.bdv_waifu.waifu_cloud.domain;

import java.time.Instant;
import java.util.UUID;

public record UserDomain(UUID id, String issuer, String subject, String username, String displayName, Instant createdAt) { }
