package com.bdv_waifu.waifu_cloud;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StartupWebTests {

	@Autowired
	private MockMvc mvc;

	@Test
	void homePageIsPublicAndRenderedThroughThymeleaf() throws Exception {
		mvc.perform(get("/"))
			.andExpect(status().isOk())
			.andExpect(view().name("index"))
			.andExpect(content().string(containsString("Waifu Cloud")));
	}

	@Test
	void staticAssetsArePublic() throws Exception {
		mvc.perform(get("/css/site.css")).andExpect(status().isOk());
		mvc.perform(get("/js/site.js")).andExpect(status().isOk());
		mvc.perform(get("/assets/luna.glb")).andExpect(status().isOk());
	}

	@Test
	void privateApiRequiresLogin() throws Exception {
		mvc.perform(get("/api/figures"))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login"));
	}

	@Test
	void csrfProtectionIsEnabled() throws Exception {
		mvc.perform(post("/login")).andExpect(status().isForbidden());
	}

}
