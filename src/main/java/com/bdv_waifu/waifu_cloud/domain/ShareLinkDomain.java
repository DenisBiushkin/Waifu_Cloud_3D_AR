package com.bdv_waifu.waifu_cloud.domain;

import java.time.Instant;
import java.util.UUID;

public record ShareLinkDomain(UUID id, UUID figureId, String token, Instant createdAt) { }
