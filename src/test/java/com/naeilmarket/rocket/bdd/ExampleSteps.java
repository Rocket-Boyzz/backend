package com.naeilmarket.rocket.bdd;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 실행 환경 확인용 예시(features/example.feature)의 연결 코드. 첫 TC .feature가 들어오면 함께 지운다.
 */
public class ExampleSteps {

	@Autowired
	private MockMvc mvc;

	private MvcResult result;

	@Given("서버가 실행 중이고")
	public void serverRunning() {
		// Spring 컨텍스트(Testcontainers PostgreSQL 포함)가 떠서 MockMvc가 주입됐는지 확인한다.
		assertThat(this.mvc).isNotNull();
	}

	@When("상태 확인 주소를 부르면")
	public void callHealth() throws Exception {
		this.result = this.mvc.perform(get("/actuator/health")).andReturn();
	}

	@Then("응답 상태 코드는 {int}이다")
	public void statusCodeIs(int expected) {
		assertThat(this.result.getResponse().getStatus()).isEqualTo(expected);
	}

	@Then("응답의 status는 {word}다")
	public void statusFieldIs(String expected) throws Exception {
		String status = JsonPath.read(this.result.getResponse().getContentAsString(), "$.status");
		assertThat(status).isEqualTo(expected);
	}

}
