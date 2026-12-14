package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.service.PublicUrlService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PublicUrlServiceTests {
	private static final String CLOSED_METRICS_URL = "http://127.0.0.1:1/quicktunnel";

	private HttpServer metricsServer;

	@AfterEach
	void stopServer() {
		if (metricsServer != null) {
			metricsServer.stop(0);
			metricsServer = null;
		}
	}

	@Test
	void nonLocalConfiguredUrlWinsEvenWhenMetricsIsUnreachable() {
		var service = new PublicUrlService(URI.create("https://waifu.example.com/"),
			CLOSED_METRICS_URL);
		assertEquals("https://waifu.example.com", service.baseUrl());
	}

	@Test
	void localConfiguredUrlUsesCloudflareQuickTunnelHostname() throws Exception {
		metricsServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		metricsServer.createContext("/quicktunnel", exchange -> {
			byte[] body = "{\"hostname\":\"demo.trycloudflare.com\"}"
				.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			try (var out = exchange.getResponseBody()) {
				out.write(body);
			}
		});
		metricsServer.start();
		String metricsUrl = "http://127.0.0.1:" + metricsServer.getAddress().getPort() + "/quicktunnel";

		var service = new PublicUrlService(URI.create("http://localhost:8080"),
			metricsUrl);
		assertEquals("https://demo.trycloudflare.com", service.baseUrl());
	}

	@Test
	void localConfiguredUrlFallsBackWhenMetricsIsUnreachable() {
		var service = new PublicUrlService(URI.create("http://localhost:8080"),
			CLOSED_METRICS_URL);
		assertEquals("http://localhost:8080", service.baseUrl());
	}
}
