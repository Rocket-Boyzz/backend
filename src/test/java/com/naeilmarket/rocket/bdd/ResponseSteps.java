package com.naeilmarket.rocket.bdd;

import java.nio.charset.StandardCharsets;

import io.cucumber.java.en.Then;

import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 여러 영역이 함께 쓰는 응답 확인 문장. 요청을 보낸 연결 코드가 {@link #remember}로 응답을 맡기고, 이 클래스의 문장이 그 응답을 본다.
 *
 * <p>
 * 같은 문장은 한 곳에만 정의할 수 있어(ADR-024) 응답 상태 코드·오류 코드 문장을 영역 Steps가 아니라 여기에 둔다. cucumber-spring이 시나리오마다
 * 새 인스턴스를 만들고 같은 시나리오의 Steps끼리는 같은 인스턴스를 주입받는다.
 */
public class ResponseSteps {

	private MvcResult last;

	/** 이 시나리오에서 마지막으로 받은 응답으로 둔다. */
	public void remember(MvcResult result) {
		this.last = result;
	}

	/** 앞 문장이 맡긴 응답. 맡긴 응답이 없으면 실패한다. */
	public MvcResult last() {
		assertThat(this.last).as("앞 문장이 보낸 요청의 응답").isNotNull();
		return this.last;
	}

	public String lastBody() throws Exception {
		return last().getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	/** "응답 상태 코드는 200이다"와 "응답 상태 코드는 404다"를 함께 받는다. 숫자 끝소리에 따라 조사만 다르다. */
	@Then("^응답 상태 코드는 (\\d+)(?:이)?다$")
	public void statusCodeIs(int expected) throws Exception {
		assertThat(last().getResponse().getStatus()).as(lastBody()).isEqualTo(expected);
	}

	/** 공통 오류 형식의 {@code error.code}(api-convention). */
	@Then("오류 코드는 {word}다")
	public void errorCodeIs(String expected) throws Exception {
		String code = JsonPath.read(lastBody(), "$.error.code");
		assertThat(code).as(lastBody()).isEqualTo(expected);
	}

}
