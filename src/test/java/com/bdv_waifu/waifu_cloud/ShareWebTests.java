package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.domain.JobStatus;
import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.entity.ShareLinkEntity;
import com.bdv_waifu.waifu_cloud.entity.UserEntity;
import com.bdv_waifu.waifu_cloud.repository.FigurePhotoRepository;
import com.bdv_waifu.waifu_cloud.repository.FigureRepository;
import com.bdv_waifu.waifu_cloud.repository.GenerationJobRepository;
import com.bdv_waifu.waifu_cloud.repository.ShareLinkRepository;
import com.bdv_waifu.waifu_cloud.repository.UserRepository;
import com.bdv_waifu.waifu_cloud.storage.ObjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestJwtKeys.Decoder.class)
class ShareWebTests {
	@Autowired MockMvc mvc;
	@MockitoBean ObjectStorage storage;
	@Autowired FigureRepository figures;
	@Autowired FigurePhotoRepository photos;
	@Autowired GenerationJobRepository jobs;
	@Autowired ShareLinkRepository shares;
	@Autowired UserRepository users;

	@BeforeEach
	void cleanDatabase() {
		shares.deleteAll();
		jobs.deleteAll();
		photos.deleteAll();
		figures.deleteAll();
		users.deleteAll();
	}

	@Test
	void uploadAcceptsPhotoAndListsItAsQueued() throws Exception {
		byte[] photo = FigureServiceTests.jpeg();
		var created = mvc.perform(multipart("/api/figures")
				.file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", photo))
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.figureId").isNotEmpty())
			.andExpect(jsonPath("$.jobId").isNotEmpty())
			.andExpect(jsonPath("$.status").value("QUEUED"))
			.andExpect(jsonPath("$.quality").value("auto"))
			.andExpect(jsonPath("$.photoCount").value(1))
			.andReturn();
		String figureId = com.jayway.jsonpath.JsonPath.parse(created.getResponse().getContentAsString()).read("$.figureId");

		mvc.perform(get("/api/figures").header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$", hasSize(1)))
			.andExpect(jsonPath("$[0].figureId").value(figureId))
			.andExpect(jsonPath("$[0].status").value("QUEUED"))
			.andExpect(jsonPath("$[0].quality").value("auto"))
			.andExpect(jsonPath("$[0].hasModel").value(false))
			.andExpect(jsonPath("$[0].mock").value(false))
			.andExpect(jsonPath("$[0].shareToken").value(nullValue()))
			.andExpect(jsonPath("$[0].shareUrl").value(nullValue()))
			.andExpect(jsonPath("$[0].photoCount").value(1))
			.andExpect(jsonPath("$[0].selectedOrdinal").value(nullValue()));

		mvc.perform(get("/api/figures/" + figureId + "/model.glb")
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isNotFound());
	}

	@Test
	void uploadRejectsNonImageAndOversizedContent() throws Exception {
		mvc.perform(multipart("/api/figures")
				.file(new MockMultipartFile("file", "x.jpg", "image/jpeg", "plain text, not a photo".getBytes()))
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isBadRequest());

		mvc.perform(multipart("/api/figures")
				.file(new MockMultipartFile("file", "big.jpg", "image/jpeg", new byte[11 * 1024 * 1024]))
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isContentTooLarge());
	}

	@Test
	void uploadRejectsNoPhotosTooManyPhotosAndCorruptSecondPhoto() throws Exception {
		mvc.perform(multipart("/api/figures").header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isBadRequest());

		var nine = multipart("/api/figures").header("Authorization", "Bearer " + TestJwtKeys.userToken());
		for (int i = 0; i < 9; i++)
			nine.file(new MockMultipartFile("files", "p" + i + ".jpg", "image/jpeg", FigureServiceTests.jpeg()));
		mvc.perform(nine).andExpect(status().isBadRequest());

		mvc.perform(multipart("/api/figures")
				.file(new MockMultipartFile("files", "ok.jpg", "image/jpeg", FigureServiceTests.jpeg()))
				.file(new MockMultipartFile("files", "bad.jpg", "image/jpeg", "not an image".getBytes()))
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.message").value(containsString("фото 2")));
	}

	@Test
	void uploadRejectsUnknownQualityAndNormalizesCaseInsensitively() throws Exception {
		mvc.perform(multipart("/api/figures")
				.file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", FigureServiceTests.jpeg()))
				.param("quality", "ultra")
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.message").value(containsString("auto, fast, standard, high, max")));

		var uploaded = mvc.perform(multipart("/api/figures")
				.file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", FigureServiceTests.jpeg()))
				.param("quality", "MAX")
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.quality").value("max"))
			.andReturn();
		String jobId = com.jayway.jsonpath.JsonPath.parse(uploaded.getResponse().getContentAsString()).read("$.jobId");
		mvc.perform(get("/api/jobs/" + jobId).header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.quality").value("max"));
	}

	@Test
	void qualityFlowsFromUploadToStatusListAndClaim() throws Exception {
		byte[] photo = FigureServiceTests.jpeg();
		var uploaded = mvc.perform(multipart("/api/figures")
				.file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", photo))
				.param("quality", "high")
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.status").value("QUEUED"))
			.andExpect(jsonPath("$.quality").value("high"))
			.andReturn();
		String figureId = com.jayway.jsonpath.JsonPath.parse(uploaded.getResponse().getContentAsString()).read("$.figureId");
		String jobId = com.jayway.jsonpath.JsonPath.parse(uploaded.getResponse().getContentAsString()).read("$.jobId");

		mvc.perform(get("/api/jobs/" + jobId).header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.quality").value("high"));

		mvc.perform(get("/api/figures").header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].figureId").value(figureId))
			.andExpect(jsonPath("$[0].quality").value("high"));

		mvc.perform(post("/internal/jobs/claim")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.figureId").value(figureId))
			.andExpect(jsonPath("$.quality").value("high"));
	}

	@Test
	void workerClaimCompleteAndShareFlowWorksEndToEnd() throws Exception {
		stubStorage();
		byte[] photo = FigureServiceTests.jpeg();
		var uploaded = mvc.perform(multipart("/api/figures")
				.file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", photo))
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isAccepted())
			.andReturn();
		String figureId = com.jayway.jsonpath.JsonPath.parse(uploaded.getResponse().getContentAsString()).read("$.figureId");

		// A user token must not claim jobs; a worker token must.
		mvc.perform(post("/internal/jobs/claim")
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isForbidden());
		mvc.perform(post("/internal/jobs/claim")).andExpect(status().isUnauthorized());
		var claimed = mvc.perform(post("/internal/jobs/claim")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.figureId").value(figureId))
			.andExpect(jsonPath("$.leaseToken").isNotEmpty())
			.andExpect(jsonPath("$.leaseSeconds").value(600))
			.andExpect(jsonPath("$.sourceUrl").value(matchesPattern("/internal/jobs/[0-9a-f-]{36}/source")))
			.andExpect(jsonPath("$.photos", hasSize(1)))
			.andExpect(jsonPath("$.photos[0].ordinal").value(1))
			.andExpect(jsonPath("$.photos[0].sourceUrl").value(matchesPattern("/internal/jobs/[0-9a-f-]{36}/source/1")))
			.andReturn();
		String jobId = com.jayway.jsonpath.JsonPath.parse(claimed.getResponse().getContentAsString()).read("$.jobId");
		String leaseToken = com.jayway.jsonpath.JsonPath.parse(claimed.getResponse().getContentAsString()).read("$.leaseToken");

		mvc.perform(get("/internal/jobs/" + jobId + "/source")
				.header("X-Lease-Token", leaseToken)
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(content().contentType("image/jpeg"));
		mvc.perform(get("/internal/jobs/" + jobId + "/source/1")
				.header("X-Lease-Token", leaseToken)
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(content().contentType("image/jpeg"));
		mvc.perform(get("/internal/jobs/" + jobId + "/source/7")
				.header("X-Lease-Token", leaseToken)
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isNotFound());

		mvc.perform(post("/internal/jobs/" + jobId + "/heartbeat")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken())
				.contentType("application/json")
				.content("{\"leaseToken\":\"" + leaseToken + "\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.leaseSeconds").value(600));

		byte[] glb = "glTF model bytes".getBytes();
		mvc.perform(multipart("/internal/jobs/" + jobId + "/complete")
				.file(new MockMultipartFile("model", "model.glb", "model/gltf-binary", glb))
				.param("leaseToken", leaseToken)
				.param("mock", "true")
				.param("selectedOrdinal", "1")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DONE"))
			.andExpect(jsonPath("$.selectedOrdinal").value(1));

		// Completing again with the now-cleared lease must be rejected.
		mvc.perform(multipart("/internal/jobs/" + jobId + "/complete")
				.file(new MockMultipartFile("model", "model.glb", "model/gltf-binary", glb))
				.param("leaseToken", leaseToken)
				.param("mock", "true")
				.param("selectedOrdinal", "1")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isConflict());

		mvc.perform(get("/api/jobs/" + jobId)
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DONE"))
			.andExpect(jsonPath("$.attempt").value(1))
			.andExpect(jsonPath("$.mock").value(true))
			.andExpect(jsonPath("$.photoCount").value(1))
			.andExpect(jsonPath("$.selectedOrdinal").value(1));

		var shared = mvc.perform(post("/api/figures/" + figureId + "/share")
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.shareToken").isNotEmpty())
			.andReturn();
		String shareToken = com.jayway.jsonpath.JsonPath.parse(shared.getResponse().getContentAsString()).read("$.shareToken");

		mvc.perform(get("/f/" + shareToken + "/model.glb"))
			.andExpect(status().isOk())
			.andExpect(content().contentType("model/gltf-binary"));
		mvc.perform(get("/f/" + shareToken + "/qr.png"))
			.andExpect(status().isOk())
			.andExpect(content().contentType("image/png"));
		mvc.perform(get("/f/unknown-token")).andExpect(status().isNotFound());
		mvc.perform(get("/f/unknown-token/qr.png")).andExpect(status().isNotFound());
	}

	@Test
	void twoPhotoUploadSelectsSecondFrameAndSharesModel() throws Exception {
		stubStorage();
		byte[] first = FigureServiceTests.jpeg();
		byte[] second = FigureServiceTests.png();
		var uploaded = mvc.perform(multipart("/api/figures")
				.file(new MockMultipartFile("files", "first.jpg", "image/jpeg", first))
				.file(new MockMultipartFile("files", "second.png", "image/png", second))
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.status").value("QUEUED"))
			.andExpect(jsonPath("$.photoCount").value(2))
			.andReturn();
		String figureId = com.jayway.jsonpath.JsonPath.parse(uploaded.getResponse().getContentAsString()).read("$.figureId");

		mvc.perform(get("/api/figures").header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].photoCount").value(2))
			.andExpect(jsonPath("$[0].selectedOrdinal").value(nullValue()));

		var claimed = mvc.perform(post("/internal/jobs/claim")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.photos", hasSize(2)))
			.andExpect(jsonPath("$.photos[0].ordinal").value(1))
			.andExpect(jsonPath("$.photos[0].sourceUrl").value(matchesPattern("/internal/jobs/[0-9a-f-]{36}/source/1")))
			.andExpect(jsonPath("$.photos[1].ordinal").value(2))
			.andExpect(jsonPath("$.photos[1].sourceUrl").value(matchesPattern("/internal/jobs/[0-9a-f-]{36}/source/2")))
			.andReturn();
		String jobId = com.jayway.jsonpath.JsonPath.parse(claimed.getResponse().getContentAsString()).read("$.jobId");
		String leaseToken = com.jayway.jsonpath.JsonPath.parse(claimed.getResponse().getContentAsString()).read("$.leaseToken");

		// Every photo is fetchable by its ordinal; the legacy path serves the first one.
		mvc.perform(get("/internal/jobs/" + jobId + "/source/1")
				.header("X-Lease-Token", leaseToken)
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(content().contentType("image/jpeg"));
		mvc.perform(get("/internal/jobs/" + jobId + "/source/2")
				.header("X-Lease-Token", leaseToken)
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(content().contentType("image/png"));
		mvc.perform(get("/internal/jobs/" + jobId + "/source")
				.header("X-Lease-Token", leaseToken)
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(content().contentType("image/jpeg"));
		mvc.perform(get("/internal/jobs/" + jobId + "/source/3")
				.header("X-Lease-Token", leaseToken)
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isNotFound());

		byte[] glb = "glTF model bytes".getBytes();

		// An unknown selectedOrdinal is a 400 and leaves the job RUNNING.
		mvc.perform(multipart("/internal/jobs/" + jobId + "/complete")
				.file(new MockMultipartFile("model", "model.glb", "model/gltf-binary", glb))
				.param("leaseToken", leaseToken)
				.param("mock", "true")
				.param("selectedOrdinal", "99")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isBadRequest());
		mvc.perform(get("/api/jobs/" + jobId)
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("RUNNING"))
			.andExpect(jsonPath("$.selectedOrdinal").value(nullValue()));

		// The same lease still works: the second frame becomes the selected one.
		mvc.perform(multipart("/internal/jobs/" + jobId + "/complete")
				.file(new MockMultipartFile("model", "model.glb", "model/gltf-binary", glb))
				.param("leaseToken", leaseToken)
				.param("mock", "true")
				.param("selectedOrdinal", "2")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DONE"))
			.andExpect(jsonPath("$.selectedOrdinal").value(2));

		mvc.perform(get("/api/jobs/" + jobId)
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DONE"))
			.andExpect(jsonPath("$.photoCount").value(2))
			.andExpect(jsonPath("$.selectedOrdinal").value(2));

		mvc.perform(get("/api/figures").header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].photoCount").value(2))
			.andExpect(jsonPath("$[0].selectedOrdinal").value(2));

		var shared = mvc.perform(post("/api/figures/" + figureId + "/share")
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andReturn();
		String shareToken = com.jayway.jsonpath.JsonPath.parse(shared.getResponse().getContentAsString()).read("$.shareToken");
		mvc.perform(get("/f/" + shareToken + "/model.glb"))
			.andExpect(status().isOk())
			.andExpect(content().contentType("model/gltf-binary"));
	}

	@Test
	void sharePageRendersIndexInGuestMode() throws Exception {
		UserEntity user = new UserEntity();
		user.setId(UUID.randomUUID());
		user.setIssuer("http://localhost:8180/realms/waifu");
		user.setSubject(UUID.randomUUID().toString());
		user.setUsername("owner");
		user.setDisplayName("Owner");
		user.setCreatedAt(Instant.now());
		users.saveAndFlush(user);

		FigureEntity figure = new FigureEntity();
		figure.setId(UUID.randomUUID());
		figure.setUserId(user.getId());
		figure.setOriginalKey("users/" + user.getId() + "/figures/" + figure.getId() + "/photos/1.jpg");
		figure.setModelKey("users/" + user.getId() + "/figures/" + figure.getId() + "/model.glb");
		figure.setMock(true);
		figure.setCreatedAt(Instant.now());
		figure.setUpdatedAt(Instant.now());
		figures.saveAndFlush(figure);

		GenerationJobEntity job = new GenerationJobEntity();
		job.setId(UUID.randomUUID());
		job.setFigureId(figure.getId());
		job.setStatus(JobStatus.DONE);
		job.setAttempt(1);
		job.setMaxAttempts(3);
		job.setCreatedAt(Instant.now());
		job.setUpdatedAt(Instant.now());
		jobs.saveAndFlush(job);

		ShareLinkEntity link = new ShareLinkEntity();
		link.setId(UUID.randomUUID());
		link.setFigureId(figure.getId());
		link.setToken("test-share-token");
		link.setCreatedAt(Instant.now());
		shares.saveAndFlush(link);

		mvc.perform(get("/f/test-share-token"))
			.andExpect(status().isOk())
			.andExpect(view().name("index"))
			.andExpect(model().attribute("shareToken", "test-share-token"))
			.andExpect(model().attribute("mock", true));
	}

	private void stubStorage() {
		byte[] original = "original-photo-bytes".getBytes();
		byte[] glb = "glTF model bytes".getBytes();
		when(storage.open(anyString())).thenAnswer(invocation -> {
			String key = invocation.getArgument(0);
			if (key.endsWith(".glb"))
				return new StoredObjectDomain(key, glb.length, "model/gltf-binary", new ByteArrayInputStream(glb));
			if (key.endsWith(".png"))
				return new StoredObjectDomain(key, original.length, "image/png", new ByteArrayInputStream(original));
			return new StoredObjectDomain(key, original.length, "image/jpeg", new ByteArrayInputStream(original));
		});
	}
}
