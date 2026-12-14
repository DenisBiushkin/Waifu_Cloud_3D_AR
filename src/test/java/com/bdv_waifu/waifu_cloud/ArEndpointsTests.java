package com.bdv_waifu.waifu_cloud;

import com.bdv_waifu.waifu_cloud.controller.web.ShareViewController;
import com.bdv_waifu.waifu_cloud.domain.StoredObjectDomain;
import com.bdv_waifu.waifu_cloud.exception.ApiExceptionHandler;
import com.bdv_waifu.waifu_cloud.exception.NotFoundException;
import com.bdv_waifu.waifu_cloud.service.ArModelService;
import com.bdv_waifu.waifu_cloud.service.ShareService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ArEndpointsTests {
	private ShareService shares;
	private MockMvc mvc;
	private byte[] model;

	@BeforeEach
	void setup() {
		shares = mock(ShareService.class);
		mvc = MockMvcBuilders.standaloneSetup(new ShareViewController(shares, new ArModelService()))
			.setControllerAdvice(new ApiExceptionHandler()).build();
		model = ArModelServiceTests.glb("{\"mesh\":0}");
		when(shares.openModel("token")).thenAnswer(call -> new StoredObjectDomain(
			"model", model.length, "model/gltf-binary", new ByteArrayInputStream(model)));
	}

	@Test
	void originalModelIsUnchangedWhenHeightIsOmitted() throws Exception {
		mvc.perform(get("/f/token/model.glb"))
			.andExpect(status().isOk()).andExpect(content().contentType("model/gltf-binary"))
			.andExpect(content().bytes(model));
	}

	@Test
	void adjustedModelHasCorrectLengthAndContentType() throws Exception {
		var response = mvc.perform(get("/f/token/model.glb").param("heightCm", "25"))
			.andExpect(status().isOk()).andExpect(content().contentType("model/gltf-binary"))
			.andReturn().getResponse();
		assertEquals(response.getContentAsByteArray().length, Integer.parseInt(response.getHeader("Content-Length")));
	}

	@Test
	void invalidHeightAndUnknownShareHaveClearHttpStatuses() throws Exception {
		mvc.perform(get("/f/token/model.glb").param("heightCm", "0")).andExpect(status().isBadRequest());
		mvc.perform(get("/f/token/model.glb").param("heightCm", "NaN")).andExpect(status().isBadRequest());
		when(shares.openModel("missing")).thenThrow(new NotFoundException("Ссылка не найдена"));
		mvc.perform(get("/f/missing/model.glb").param("heightCm", "25")).andExpect(status().isNotFound());
	}

	@Test
	void qrEndpointPassesTheChosenHeightAndRejectsBadValues() throws Exception {
		byte[] png = {1, 2, 3};
		when(shares.qrPng("token", 35)).thenReturn(png);
		mvc.perform(get("/f/token/qr.png").param("heightCm", "35"))
			.andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(content().bytes(png));
		verify(shares).qrPng("token", 35);
		mvc.perform(get("/f/token/qr.png").param("heightCm", "101")).andExpect(status().isBadRequest());
	}
}
