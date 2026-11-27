package com.bdv_waifu.waifu_cloud.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Reconstruction quality preset chosen by the user at upload. The backend only
 * stores, validates and forwards the value; the worker maps it to the actual
 * reconstruction resolution. Persisted as the lowercase enum name in
 * generation_jobs.quality (VARCHAR(16)).
 */
public enum Quality {
	AUTO, FAST, STANDARD, HIGH, MAX;

	/** Case-insensitive parse; null or blank means AUTO; unknown values throw IllegalArgumentException. */
	public static Quality from(String value) {
		if (value == null || value.isBlank()) return AUTO;
		return Quality.valueOf(value.trim().toUpperCase(Locale.ROOT));
	}

	/** Lowercase name persisted in generation_jobs.quality and sent in DTOs. */
	public String stored() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** Comma-separated list of the allowed lowercase values, for error messages. */
	public static String allowedList() {
		return Arrays.stream(values()).map(Quality::stored).collect(Collectors.joining(", "));
	}
}
