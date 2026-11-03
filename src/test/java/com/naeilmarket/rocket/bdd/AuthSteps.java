package com.naeilmarket.rocket.bdd;

import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.error.ErrorResponse;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.dashboard.dto.ProductMetricsResponse;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 권한 분리(features/auth.feature) 문장의 연결 코드. 기업 계정 로그인 문장은 다른 영역(진열 요청의 기업 K)도 함께 쓴다.
 *
 * <ul>
 * <li>기업(A·B·K)·상품(A1·B1) 이름은 시나리오 안에서만 쓰는 별칭이다. 행은 시나리오마다 {@link MetricsTestData}로 새로 넣는다.</li>
 * <li>"로그인해 있고"는 그 기업의 액세스 토큰을 만들어 둔다. 앞 문장이 준비하지 않은 기업이면 그 기업을 새로 만든다(진열 요청 배경의 기업 K).</li>
 * <li>"대시보드"는 지표 API {@code GET /company/products/{productId}/metrics}다(ROC-134). 응답은 {@link ResponseSteps}에 맡겨 상태
 * 코드·오류 코드 문장이 본다.</li>
 * <li>상품은 하루 전(지금 시계 기준)에 진열된 것으로 넣는다. 운영 기간(진열일 ~ 오늘)이 비지 않게 하려는 것이다.</li>
 * </ul>
 */
public class AuthSteps {

	private static final String COMPANY_PRODUCTS = "/api/v1/company/products";

	private static final Duration LISTED_BEFORE_NOW = Duration.ofDays(1);

	/** 공통 오류 형식의 최상위 키({@link ErrorResponse}의 필드, 지금은 {@code error} 하나). 거부 응답의 최상위 키는 정확히 이것뿐이어야 한다. */
	private static final List<String> ERROR_KEYS = componentNames(ErrorResponse.class);

	/**
	 * 지표 응답의 최상위 키({@link ProductMetricsResponse}의 필드: productId·range·collection·core·conversionRate·trend·segments).
	 * 거부 응답에는 어느 깊이에도 하나도 없어야 한다.
	 */
	private static final List<String> METRICS_KEYS = componentNames(ProductMetricsResponse.class);

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private MutableClock clock;

	@Autowired
	private ResponseSteps response;

	private final Map<String, UUID> companies = new HashMap<>();

	private final Map<String, TestProduct> products = new HashMap<>();

	private final Map<String, String> companyTokens = new HashMap<>();

	private String loggedInCompany;

	/** 두 기업을 새로 만들고, 그중 한 기업의 진열된 상품을 넣는다. 소유 기업이 두 기업 중 하나가 아니면 문장끼리 맞지 않아 실패한다. */
	@Given("기업 {word}와 기업 {word}가 있고 상품 {word}은 기업 {word}의 상품이다")
	public void companiesAndProduct(String first, String second, String product, String owner) {
		assertThat(first).as("서로 다른 두 기업").isNotEqualTo(second);
		assertThat(owner).as("상품 " + product + "의 소유 기업").isIn(first, second);
		MetricsTestData data = data();
		this.companies.computeIfAbsent(first, (alias) -> data.insertCompany());
		this.companies.computeIfAbsent(second, (alias) -> data.insertCompany());
		assertThat(this.products).as("앞 문장에 나온 상품").doesNotContainKey(product);
		this.products.put(product,
				data.insertListedProduct(companyId(owner), this.clock.instant().minus(LISTED_BEFORE_NOW)));
	}

	@Given("기업 {word} 계정으로 로그인해 있고")
	public void companyLoggedIn(String company) {
		UUID id = this.companies.computeIfAbsent(company, (alias) -> data().insertCompany());
		this.companyTokens.put(company, this.tokens.issueAccessToken(id, AccountRole.COMPANY));
		this.loggedInCompany = company;
	}

	@When("상품 {word}의 대시보드를 요청하면")
	public void requestDashboard(String product) throws Exception {
		TestProduct target = product(product);
		this.response.remember(this.mvc
			.perform(get(COMPANY_PRODUCTS + "/" + target.id() + "/metrics").header(HttpHeaders.AUTHORIZATION,
					"Bearer " + loggedInToken()))
			.andReturn());
	}

	/**
	 * 세 가지를 본다. 응답의 최상위 키가 정확히 공통 오류 형식의 키({@link #ERROR_KEYS})인지, 응답 JSON의 모든 깊이의 키에 지표 응답의 키
	 * ({@link #METRICS_KEYS})가 하나도 없는지, 본문 어디에도 그 상품의 ID와 상품명이 없는지. 상품 ID는 uuid라 다른 값(requestId 등)에 우연히
	 * 들어갈 일이 없어 본문 글자로 찾는다.
	 */
	@Then("응답에 상품 {word}의 지표가 없다")
	public void noMetricsOf(String product) throws Exception {
		TestProduct target = product(product);
		String body = this.response.lastBody();
		Object json = JsonPath.parse(body).json();
		assertThat(json).as("응답 본문: " + body).isInstanceOf(Map.class);
		List<String> topLevelKeys = ((Map<?, ?>) json).keySet().stream().map(String::valueOf).toList();
		assertThat(topLevelKeys).as("응답 최상위 키: " + body).containsExactlyInAnyOrderElementsOf(ERROR_KEYS);
		List<String> keys = new ArrayList<>();
		collectKeys(json, keys);
		assertThat(keys).as("응답 키: " + body).doesNotContainAnyElementsOf(METRICS_KEYS);
		assertThat(body).doesNotContain(target.id().toString()).doesNotContain(target.name());
	}

	/** 그 기업 별칭의 계정 ID. 앞 문장이 준비하지 않은 기업이면 실패한다. */
	public UUID companyId(String alias) {
		assertThat(this.companies).as("앞 문장이 준비한 기업 " + alias).containsKey(alias);
		return this.companies.get(alias);
	}

	/** 그 기업 별칭으로 로그인한 액세스 토큰. 로그인 문장이 없었으면 실패한다. */
	public String companyToken(String alias) {
		assertThat(this.companyTokens).as("로그인한 기업 " + alias).containsKey(alias);
		return this.companyTokens.get(alias);
	}

	private String loggedInToken() {
		assertThat(this.loggedInCompany).as("앞 문장에서 로그인한 기업").isNotNull();
		return companyToken(this.loggedInCompany);
	}

	private TestProduct product(String alias) {
		assertThat(this.products).as("앞 문장이 준비한 상품 " + alias).containsKey(alias);
		return this.products.get(alias);
	}

	private MetricsTestData data() {
		return new MetricsTestData(this.jdbc);
	}

	private static List<String> componentNames(Class<? extends Record> type) {
		return Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).toList();
	}

	private static void collectKeys(Object node, List<String> keys) {
		if (node instanceof Map<?, ?> map) {
			map.forEach((key, value) -> {
				keys.add(String.valueOf(key));
				collectKeys(value, keys);
			});
		}
		else if (node instanceof List<?> list) {
			list.forEach((value) -> collectKeys(value, keys));
		}
	}

}
