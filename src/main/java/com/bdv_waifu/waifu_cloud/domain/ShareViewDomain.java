package com.bdv_waifu.waifu_cloud.domain;

import java.util.UUID;

/** Public view of a resolved share link, without storage or HTTP concerns. */
public record ShareViewDomain(UUID figureId, String token, String modelKey, boolean mock, String figureName) { }
