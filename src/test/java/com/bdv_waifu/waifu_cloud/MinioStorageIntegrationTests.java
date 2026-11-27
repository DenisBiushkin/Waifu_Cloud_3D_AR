package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.config.MinioProperties;
import com.bdv_waifu.waifu_cloud.storage.ObjectStorage;
import io.minio.MinioClient;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@SpringBootTest
@ActiveProfiles("storage-integration")
class MinioStorageIntegrationTests {
	@Autowired ObjectStorage storage;
	@Autowired MinioProperties properties;
	@Autowired MinioClient client;

	@Test void roundTripWorksThroughPortAndAnonymousReadIsDenied() throws Exception {
		String key = "integration/" + UUID.randomUUID() + ".txt";
		byte[] content = "private figure source".getBytes(StandardCharsets.UTF_8);
		assertFalse(storage.exists(key));
		try {
			storage.put(key, new ByteArrayInputStream(content), content.length, "text/plain");
			assertTrue(storage.exists(key));
			try (var object = storage.open(key)) {
				assertEquals(content.length, object.size());
				assertEquals("text/plain", object.contentType());
				assertArrayEquals(content, object.content().readAllBytes());
			}
			var uri = URI.create(properties.endpoint() + "/" + properties.bucket() + "/" + key);
			var anonymous = HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.discarding());
			assertEquals(403, anonymous.statusCode());
		} finally { storage.delete(key); }
		assertFalse(storage.exists(key));
	}

	@Test void applicationCredentialsCannotAccessUnassignedBuckets() {
		var failure = assertThrows(ErrorResponseException.class, () -> client.statObject(
			StatObjectArgs.builder().bucket("waifu-unassigned-probe").object("probe").build()));
		assertEquals("AccessDenied", failure.errorResponse().code());
	}
}
