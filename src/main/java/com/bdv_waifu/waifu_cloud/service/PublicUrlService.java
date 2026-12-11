package com.bdv_waifu.waifu_cloud.service;

import com.bdv_waifu.waifu_cloud.config.BackendProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Canonical public base URL for share links and QR codes.
 *
 * <p>Priority:
 * <ol>
 *   <li>Explicit non-local {@code app.backend.url} (BACKEND_URL) — manual override.</li>
 *   <li>Cloudflare quick-tunnel hostname from cloudflared's metrics endpoint
 *       ({@code /quicktunnel}); URL is discovered automatically, no .env edits.</li>
 *   <li>Configured URL as-is (localhost fallback — phone cannot reach it).</li>
 * </ol>
 *
 * <p>The quick-tunnel result is cached briefly (30 s positive, 10 s negative)
 * so QR/share requests do not hit the metrics endpoint every time.
 */
@Service
public class PublicUrlService {
	public static final String DEFAULT_METRICS_URL = "http://cloudflared:2000/quicktunnel";

	private static final Duration POSITIVE_TTL = Duration.ofSeconds(30);
	private static final Duration NEGATIVE_TTL = Duration.ofSeconds(10);
	private static final Set<String> LOCAL_HOSTS =
		Set.of("localhost", "127.0.0.1", "0.0.0.0", "::1", "[::1]");
	private static final Pattern HOSTNAME =
		Pattern.compile("\"hostname\"\\s*:\\s*\"([^\"]+)\"");

	private final URI configured;
	private final String metricsUrl;
	private final HttpClient http;

	private volatile String cachedUrl;
	private volatile boolean cachedNegative;
	private volatile Instant cachedAt = Instant.EPOCH;

	@Autowired
	public PublicUrlService(BackendProperties backend,
		@Value("${app.cloudflare.metrics-url:" + DEFAULT_METRICS_URL + "}") String metricsUrl) {
		this(backend.url(), metricsUrl);
	}

	/** Visible for tests: empty metricsUrl disables tunnel discovery. */
	public PublicUrlService(URI configured, String metricsUrl) {
		this.configured = configured;
		this.metricsUrl = metricsUrl == null ? "" : metricsUrl.trim();
		this.http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(2))
			.build();
	}

	/** Base URL without a trailing slash, e.g. {@code https://demo.trycloudflare.com}. */
	public String baseUrl() {
		String tunnel = quickTunnelUrl();
		if (tunnel != null) {
			return tunnel;
		}
		return stripTrailingSlash(configured.toString());
	}

	private String quickTunnelUrl() {
		// A real external URL from .env wins; only localhost triggers discovery.
		if (!isLocal(configured.getHost())) {
			return null;
		}
		if (metricsUrl.isEmpty()) {
			return null;
		}
		Instant now = Instant.now();
		Duration ttl = cachedNegative ? NEGATIVE_TTL : POSITIVE_TTL;
		if (cachedAt.plus(ttl).isAfter(now)) {
			return cachedUrl;
		}
		try {
			HttpRequest request = HttpRequest.newBuilder(URI.create(metricsUrl))
				.timeout(Duration.ofSeconds(2))
				.GET()
				.build();
			HttpResponse<String> response = http.send(request,
				HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() == 200) {
				Matcher matcher = HOSTNAME.matcher(response.body());
				String hostname = matcher.find() ? matcher.group(1).trim() : "";
				if (!hostname.isEmpty()) {
					cachedUrl = "https://" + stripTrailingSlash(hostname);
					cachedNegative = false;
					cachedAt = now;
					return cachedUrl;
				}
			}
		} catch (Exception ignored) {
			// cloudflared not up yet / no network: fall back to configured URL.
		}
		cachedUrl = null;
		cachedNegative = true;
		cachedAt = now;
		return null;
	}

	private static boolean isLocal(String host) {
		return host == null || host.isBlank() || LOCAL_HOSTS.contains(host.toLowerCase());
	}

	private static String stripTrailingSlash(String value) {
		int end = value.length();
		while (end > 0 && value.charAt(end - 1) == '/') {
			end--;
		}
		return value.substring(0, end);
	}
}
