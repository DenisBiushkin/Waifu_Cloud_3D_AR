package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.domain.JobStatus;
import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import com.bdv_waifu.waifu_cloud.entity.FigureEntity;
import com.bdv_waifu.waifu_cloud.entity.GenerationJobEntity;
import com.bdv_waifu.waifu_cloud.entity.ShareLinkEntity;
import com.bdv_waifu.waifu_cloud.entity.UserEntity;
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
	@Autowired GenerationJobRepository jobs;
	@Autowired ShareLinkRepository shares;
	@Autowired UserRepository users;

	@BeforeEach
	void cleanDatabase() {
		shares.deleteAll();
		jobs.deleteAll();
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
			.andReturn();
		String figureId = com.jayway.jsonpath.JsonPath.parse(created.getResponse().getContentAsString()).read("$.figureId");

		mvc.perform(get("/api/figures").header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$", hasSize(1)))
			.andExpect(jsonPath("$[0].figureId").value(figureId))
			.andExpect(jsonPath("$[0].status").value("QUEUED"))
			.andExpect(jsonPath("$[0].hasModel").value(false))
			.andExpect(jsonPath("$[0].mock").value(false))
			.andExpect(jsonPath("$[0].shareToken").value(nullValue()))
			.andExpect(jsonPath("$[0].shareUrl").value(nullValue()));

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
			.andExpect(jsonPath("$.leaseSeconds").value(60))
			.andExpect(jsonPath("$.sourceUrl").value(matchesPattern("/internal/jobs/[0-9a-f-]{36}/source")))
			.andReturn();
		String jobId = com.jayway.jsonpath.JsonPath.parse(claimed.getResponse().getContentAsString()).read("$.jobId");
		String leaseToken = com.jayway.jsonpath.JsonPath.parse(claimed.getResponse().getContentAsString()).read("$.leaseToken");

		mvc.perform(get("/internal/jobs/" + jobId + "/source")
				.header("X-Lease-Token", leaseToken)
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(content().contentType("image/jpeg"));

		mvc.perform(post("/internal/jobs/" + jobId + "/heartbeat")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken())
				.contentType("application/json")
				.content("{\"leaseToken\":\"" + leaseToken + "\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.leaseSeconds").value(60));

		byte[] glb = "glTF model bytes".getBytes();
		mvc.perform(multipart("/internal/jobs/" + jobId + "/complete")
				.file(new MockMultipartFile("model", "model.glb", "model/gltf-binary", glb))
				.param("leaseToken", leaseToken)
				.param("mock", "true")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DONE"));

		// Completing again with the now-cleared lease must be rejected.
		mvc.perform(multipart("/internal/jobs/" + jobId + "/complete")
				.file(new MockMultipartFile("model", "model.glb", "model/gltf-binary", glb))
				.param("leaseToken", leaseToken)
				.param("mock", "true")
				.header("Authorization", "Bearer " + TestJwtKeys.workerToken()))
			.andExpect(status().isConflict());

		mvc.perform(get("/api/jobs/" + jobId)
				.header("Authorization", "Bearer " + TestJwtKeys.userToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DONE"))
			.andExpect(jsonPath("$.attempt").value(1))
			.andExpect(jsonPath("$.mock").value(true));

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
		figure.setOriginalKey("users/" + user.getId() + "/figures/" + figure.getId() + "/original.jpg");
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
			return new StoredObjectDomain(key, original.length, "image/jpeg", new ByteArrayInputStream(original));
		});
	}
}
