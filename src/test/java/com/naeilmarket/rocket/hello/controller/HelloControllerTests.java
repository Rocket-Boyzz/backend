package com.naeilmarket.rocket.hello.controller;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.naeilmarket.rocket.common.config.SecurityConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 샘플 API는 공개 경로라 인증 없이 부른다. 보안 설정은 실제 것을 그대로 쓴다.
@WebMvcTest(HelloController.class)
@Import(SecurityConfig.class)
class HelloControllerTests {

	@Autowired
	private MockMvc mvc;

	@Test
	void helloWithoutNameUsesDefault() throws Exception {
		this.mvc.perform(get("/api/v1/hello"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.message").value("Hello, World!"));
	}

	@Test
	void helloWithName() throws Exception {
		this.mvc.perform(get("/api/v1/hello").param("name", "내일의 장"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.message").value("Hello, 내일의 장!"));
	}

	@Test
	void tooLongNameReturnsCommonErrorFormat() throws Exception {
		MvcResult result = this.mvc.perform(get("/api/v1/hello").param("name", "a".repeat(21)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andExpect(jsonPath("$.error.details.fields[0].field").value("name"))
			.andExpect(header().exists("X-Request-Id"))
			.andReturn();
		String requestId = result.getResponse().getHeader("X-Request-Id");
		assertThat(requestId).startsWith("req_");
		assertThat(result.getResponse().getContentAsString()).contains("\"requestId\":\"" + requestId + "\"");
	}

	@Test
	void blankBodyFieldReturnsFieldDetails() throws Exception {
		this.mvc.perform(post("/api/v1/hello").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andExpect(jsonPath("$.error.details.fields[0].field").value("name"));
	}

	@Test
	void malformedBodyReturnsInvalidInput() throws Exception {
		this.mvc.perform(post("/api/v1/hello").contentType(MediaType.APPLICATION_JSON).content("{not json"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
	}

	// 공개 경로 밖이라 인증된 사용자로 부른다. 인증이 없으면 404 대신 401이 나간다.
	@Test
	@WithMockUser
	void unknownPathReturnsNotFound() throws Exception {
		this.mvc.perform(get("/api/v1/nothing-here"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
	}

}
