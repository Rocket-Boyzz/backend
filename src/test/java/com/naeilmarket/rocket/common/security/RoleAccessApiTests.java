package com.naeilmarket.rocket.common.security;

import java.net.URI;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.common.config.SecurityConfig;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 경로별 역할 규칙과 소유 확인을 실제 보안 설정으로 확인한다. 기능 API가 아직 없어 명세 경로마다 테스트 전용 컨트롤러
 * ({@link StubController})를 둔다. 대표 경로마다 비회원 401, 허용 역할 200, 비허용 역할 403 + 코드다.
 */
@WebMvcTest(controllers = RoleAccessApiTests.StubController.class)
@Import({ SecurityConfig.class, RoleAccessApiTests.StubController.class })
// 역할 매트릭스(@MethodSource)를 인스턴스 메서드로 만들기 위해 인스턴스를 테스트 클래스당 하나로 둔다.
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RoleAccessApiTests {

	private static final Set<AccountRole> CONSUMER = EnumSet.of(AccountRole.CONSUMER);

	private static final Set<AccountRole> COMPANY = EnumSet.of(AccountRole.COMPANY);

	private static final Set<AccountRole> OPERATOR = EnumSet.of(AccountRole.OPERATOR);

	private static final Set<AccountRole> CONSUMER_OR_OPERATOR = EnumSet.of(AccountRole.CONSUMER,
			AccountRole.OPERATOR);

	private static final Set<AccountRole> ANY_ROLE = EnumSet.allOf(AccountRole.class);

	private static final String ID = "8f0c1e2a-0000-4000-8000-000000000001";

	private static final UUID COMPANY_A = UUID.randomUUID();

	private static final UUID COMPANY_B = UUID.randomUUID();

	private static final UUID PRODUCT_OF_B = UUID.randomUUID();

	private static final String PRODUCT_OF_B_NAME = "기업B-비공개-상품명";

	private static final UUID CONSUMER_A = UUID.randomUUID();

	private static final UUID CONSUMER_B = UUID.randomUUID();

	private static final UUID ORDER_OF_B = UUID.randomUUID();

	private static final String ORDER_OF_B_MEMO = "소비자B-주문-메모";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JwtTokenService tokens;

	/**
	 * API 명세서 §4~§12의 호출자. 같은 접두가 갈리는 곳(GET /categories는 모든 역할, 그 아래 price-stats는 기업)도 넣었다.
	 * 소유 확인 경로(#29 주문 상세, #31 지표)는 허용 역할이 200을 받도록 자원 소유자 계정으로 부른다({@link #accountIdFor}).
	 */
	static Stream<Rule> rules() {
		return Stream.of(rule(HttpMethod.PUT, "/api/v1/consumers/me/profile", CONSUMER),
				rule(HttpMethod.GET, "/api/v1/consumers/me", CONSUMER),
				rule(HttpMethod.GET, "/api/v1/categories", ANY_ROLE),
				rule(HttpMethod.GET, "/api/v1/categories/12/price-stats", COMPANY),
				rule(HttpMethod.POST, "/api/v1/idea-analyses", COMPANY),
				rule(HttpMethod.POST, "/api/v1/product-images", COMPANY),
				rule(HttpMethod.POST, "/api/v1/product-drafts", COMPANY),
				rule(HttpMethod.GET, "/api/v1/product-drafts", COMPANY),
				rule(HttpMethod.GET, "/api/v1/product-drafts/" + ID, COMPANY),
				rule(HttpMethod.POST, "/api/v1/intro-drafts", COMPANY),
				rule(HttpMethod.POST, "/api/v1/product-image-generations", COMPANY),
				rule(HttpMethod.POST, "/api/v1/product-drafts/" + ID + "/revisions", COMPANY),
				rule(HttpMethod.POST, "/api/v1/product-drafts/" + ID + "/submit", COMPANY),
				rule(HttpMethod.GET, "/api/v1/operator/product-reviews", OPERATOR),
				rule(HttpMethod.GET, "/api/v1/operator/product-reviews/" + ID, OPERATOR),
				rule(HttpMethod.POST, "/api/v1/operator/product-reviews/" + ID + "/approve", OPERATOR),
				rule(HttpMethod.POST, "/api/v1/operator/product-reviews/" + ID + "/reject", OPERATOR),
				rule(HttpMethod.GET, "/api/v1/company/products", COMPANY),
				rule(HttpMethod.PATCH, "/api/v1/company/products/" + ID, COMPANY),
				rule(HttpMethod.GET, "/api/v1/products", CONSUMER_OR_OPERATOR),
				rule(HttpMethod.GET, "/api/v1/products/" + ID, CONSUMER_OR_OPERATOR),
				rule(HttpMethod.POST, "/api/v1/virtual-orders", CONSUMER, ErrorCode.CONSUMER_ONLY),
				rule(HttpMethod.GET, "/api/v1/virtual-orders", CONSUMER, ErrorCode.CONSUMER_ONLY),
				rule(HttpMethod.GET, "/api/v1/virtual-orders/summary", CONSUMER, ErrorCode.CONSUMER_ONLY),
				rule(HttpMethod.GET, "/api/v1/virtual-orders/" + ORDER_OF_B, CONSUMER, ErrorCode.CONSUMER_ONLY),
				rule(HttpMethod.POST, "/api/v1/events", CONSUMER, ErrorCode.CONSUMER_ONLY),
				rule(HttpMethod.GET, "/api/v1/world-cups", CONSUMER, ErrorCode.CONSUMER_ONLY),
				rule(HttpMethod.GET, "/api/v1/world-cups/" + ID, CONSUMER, ErrorCode.CONSUMER_ONLY),
				rule(HttpMethod.POST, "/api/v1/world-cups/" + ID + "/results", CONSUMER, ErrorCode.CONSUMER_ONLY),
				rule(HttpMethod.POST, "/api/v1/company/world-cups", COMPANY),
				rule(HttpMethod.POST, "/api/v1/company/world-cups/" + ID + "/close", COMPANY),
				rule(HttpMethod.GET, "/api/v1/company/products/" + PRODUCT_OF_B + "/metrics", COMPANY),
				rule(HttpMethod.POST, "/api/v1/company/products/" + ID + "/insights", COMPANY),
				rule(HttpMethod.GET, "/api/v1/ai-jobs/" + ID, COMPANY),
				// 규칙 표에 없는 경로는 인증만 본다.
				rule(HttpMethod.GET, "/api/v1/unlisted", ANY_ROLE));
	}

	Stream<Arguments> rulesByRole() {
		return rules().flatMap((rule) -> Stream.of(AccountRole.values()).map((role) -> Arguments.of(rule, role)));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("rules")
	@DisplayName("비회원(토큰 없음)은 보호 경로에서 401 UNAUTHORIZED다")
	void anonymousIsUnauthorized(Rule rule) throws Exception {
		MvcResult result = this.mvc.perform(request(rule.method(), rule.path())).andReturn();

		assertError(result, 401, ErrorCode.UNAUTHORIZED);
	}

	@ParameterizedTest(name = "{0} as {1}")
	@MethodSource("rulesByRole")
	@DisplayName("허용 역할은 200, 비허용 역할은 403과 경로에 맞는 코드다")
	void roleMatrix(Rule rule, AccountRole role) throws Exception {
		MvcResult result = this.mvc.perform(as(request(rule.method(), rule.path()), accountIdFor(role), role))
			.andReturn();

		if (rule.allowed().contains(role)) {
			assertThat(result.getResponse().getStatus()).isEqualTo(200);
			assertThat(result.getResponse().getContentAsString()).doesNotContain("\"error\"");
		}
		else {
			assertError(result, 403, rule.deniedCode());
		}
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(value = AccountRole.class, names = "CONSUMER", mode = EnumSource.Mode.EXCLUDE)
	@DisplayName("경로 끝에 /를 붙여도 역할 규칙을 피하지 못한다")
	void trailingSlashDoesNotBypassRules(AccountRole role) throws Exception {
		assertError(this.mvc.perform(as(request(HttpMethod.POST, "/api/v1/virtual-orders/"), UUID.randomUUID(), role))
			.andReturn(), 403, ErrorCode.CONSUMER_ONLY);
		if (role != AccountRole.COMPANY) {
			assertError(this.mvc.perform(as(request(HttpMethod.GET, "/api/v1/company/products/"), UUID.randomUUID(),
					role)).andReturn(), 403, ErrorCode.FORBIDDEN);
		}
	}

	/**
	 * 비허용 역할이 경로 모양을 바꿔 역할 규칙을 피하려는 요청. 어느 것도 핸들러에 닿지 않는다(200이 아니다).
	 * <ul>
	 * <li>400: Spring Security StrictHttpFirewall이 세미콜론·인코딩된 슬래시·{@code //}·{@code ..}·{@code .}를 거부한다.
	 * MockMvc에서는 방화벽의 기본 처리기(HttpStatusRequestRejectedHandler)가 상태만 쓰고 본문은 비어 있다. 실제 Tomcat은
	 * 이보다 먼저 인코딩된 슬래시 등을 스스로 거부할 수 있고, 400 응답 본문 형식은 이 테스트로 확인하지 않는다.</li>
	 * <li>404: 대소문자가 다른 경로는 역할 규칙에 걸리지 않지만(인증만 확인) Spring MVC도 대소문자를 구분해 핸들러가 없다.</li>
	 * <li>403: 퍼센트 인코딩한 글자({@code %63}=c)는 디코딩한 뒤 규칙과 맞춰 보므로 그대로 거부된다.</li>
	 * </ul>
	 * URI를 {@link URI}로 넘겨 MockMvc가 다시 인코딩하지 않게 한다.
	 */
	Stream<Arguments> bypassAttempts() {
		return Stream.of(
				Arguments.of(HttpMethod.POST, "/api/v1/virtual-orders;a=b", AccountRole.COMPANY, 400),
				Arguments.of(HttpMethod.POST, "/api/v1/events;a=b", AccountRole.OPERATOR, 400),
				Arguments.of(HttpMethod.GET, "/api/v1/Virtual-Orders", AccountRole.COMPANY, 404),
				Arguments.of(HttpMethod.GET, "/api/v1/Company/products", AccountRole.CONSUMER, 404),
				Arguments.of(HttpMethod.GET, "/api/v1/company%2Fproducts", AccountRole.CONSUMER, 400),
				Arguments.of(HttpMethod.GET, "/api/v1//company/products", AccountRole.CONSUMER, 400),
				Arguments.of(HttpMethod.GET, "/api/v1/company/../products", AccountRole.CONSUMER, 400),
				Arguments.of(HttpMethod.GET, "/api/v1/products/../company/products", AccountRole.CONSUMER, 400),
				Arguments.of(HttpMethod.GET, "/api/v1/company/./products", AccountRole.CONSUMER, 400),
				Arguments.of(HttpMethod.GET, "/api/v1/company/products;jsessionid=x", AccountRole.CONSUMER, 400),
				Arguments.of(HttpMethod.GET, "/api/v1/operator%2Fproduct-reviews", AccountRole.COMPANY, 400),
				Arguments.of(HttpMethod.GET, "/api/v1/%63ompany/products", AccountRole.CONSUMER, 403));
	}

	@ParameterizedTest(name = "{1} as {2} -> {3}")
	@MethodSource("bypassAttempts")
	@DisplayName("세미콜론·대소문자·인코딩·이중 슬래시·상대 경로로 역할 규칙을 피하지 못한다")
	void pathTricksDoNotBypassRules(HttpMethod method, String rawPath, AccountRole role, int expectedStatus)
			throws Exception {
		MvcResult result = this.mvc.perform(as(request(method, URI.create(rawPath)), UUID.randomUUID(), role))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(expectedStatus);
		assertThat(result.getResponse().getContentAsString()).doesNotContain("\"stub\"");
	}

	@Test
	@DisplayName("비회원 경로(소셜 로그인·사업자등록번호 확인)는 토큰 없이, 잘못된 토큰을 함께 보내도 열려 있다")
	void publicPathsStayOpen() throws Exception {
		for (String path : new String[] { "/api/v1/consumers/oauth/kakao", "/api/v1/companies/bizno-check" }) {
			assertThat(this.mvc.perform(request(HttpMethod.POST, path)).andReturn().getResponse().getStatus())
				.isEqualTo(200);
			assertThat(this.mvc
				.perform(request(HttpMethod.POST, path).header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
				.andReturn()
				.getResponse()
				.getStatus()).isEqualTo(200);
		}
	}

	@Test
	@DisplayName("가입용 토큰은 가입 완료(PUT /consumers/me/profile)에서만 통과하고 다른 규칙 경로에서는 401이다")
	void signupTokenOnlyOnProfilePath() throws Exception {
		String signupToken = "Bearer " + this.tokens.issueSignupToken("kakao", "uid-" + UUID.randomUUID());

		assertThat(this.mvc
			.perform(request(HttpMethod.PUT, "/api/v1/consumers/me/profile").header(HttpHeaders.AUTHORIZATION,
					signupToken))
			.andReturn()
			.getResponse()
			.getStatus()).isEqualTo(200);
		rules().filter((rule) -> !(rule.method() == HttpMethod.PUT && rule.path().equals("/api/v1/consumers/me/profile")))
			.forEach((rule) -> {
				try {
					assertError(this.mvc
						.perform(request(rule.method(), rule.path()).header(HttpHeaders.AUTHORIZATION, signupToken))
						.andReturn(), 401, ErrorCode.UNAUTHORIZED);
				}
				catch (Exception ex) {
					throw new AssertionError(rule + " failed", ex);
				}
			});
	}

	@Test
	@DisplayName("기업 A가 기업 B 상품의 지표를 요청하면 403 FORBIDDEN_COMPANY이고 B의 데이터가 응답에 없다")
	void companyCannotReadOtherCompanyProduct() throws Exception {
		MvcResult result = this.mvc
			.perform(as(request(HttpMethod.GET, "/api/v1/company/products/" + PRODUCT_OF_B + "/metrics"), COMPANY_A,
					AccountRole.COMPANY))
			.andReturn();

		assertError(result, 403, ErrorCode.FORBIDDEN_COMPANY);
		assertThat(result.getResponse().getContentAsString()).doesNotContain(PRODUCT_OF_B_NAME)
			.doesNotContain("views")
			.doesNotContain(COMPANY_B.toString());
	}

	@Test
	@DisplayName("URL 쿼리에 B의 companyId를 넣어도 소유 확인은 토큰으로 해서 거부된다")
	void urlCompanyIdIsIgnored() throws Exception {
		MvcResult result = this.mvc
			.perform(as(request(HttpMethod.GET, "/api/v1/company/products/" + PRODUCT_OF_B + "/metrics")
				.queryParam("companyId", COMPANY_B.toString()), COMPANY_A, AccountRole.COMPANY))
			.andReturn();

		assertError(result, 403, ErrorCode.FORBIDDEN_COMPANY);
		assertThat(result.getResponse().getContentAsString()).doesNotContain(PRODUCT_OF_B_NAME);
	}

	@Test
	@DisplayName("소유 기업 B는 자사 상품 지표를 받는다")
	void ownerCompanyCanReadOwnProduct() throws Exception {
		MvcResult result = this.mvc
			.perform(as(request(HttpMethod.GET, "/api/v1/company/products/" + PRODUCT_OF_B + "/metrics"), COMPANY_B,
					AccountRole.COMPANY))
			.andReturn();

		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		assertThat(result.getResponse().getContentAsString()).contains(PRODUCT_OF_B_NAME);
	}

	@Test
	@DisplayName("소비자 A가 소비자 B의 주문을 요청하면 403 FORBIDDEN_ORDER이고 B의 주문 내용이 응답에 없다")
	void consumerCannotReadOtherConsumerOrder() throws Exception {
		MvcResult denied = this.mvc
			.perform(as(request(HttpMethod.GET, "/api/v1/virtual-orders/" + ORDER_OF_B), CONSUMER_A,
					AccountRole.CONSUMER))
			.andReturn();
		assertError(denied, 403, ErrorCode.FORBIDDEN_ORDER);
		assertThat(denied.getResponse().getContentAsString()).doesNotContain(ORDER_OF_B_MEMO);

		MvcResult own = this.mvc
			.perform(as(request(HttpMethod.GET, "/api/v1/virtual-orders/" + ORDER_OF_B), CONSUMER_B,
					AccountRole.CONSUMER))
			.andReturn();
		assertThat(own.getResponse().getStatus()).isEqualTo(200);
		assertThat(own.getResponse().getContentAsString()).contains(ORDER_OF_B_MEMO);
	}

	/**
	 * 역할 매트릭스에서 쓸 계정 ID. 소유 확인 경로에서 허용 역할이 200을 받도록 기업·소비자는 자원 소유자 B로 부른다.
	 */
	private static UUID accountIdFor(AccountRole role) {
		return switch (role) {
			case COMPANY -> COMPANY_B;
			case CONSUMER -> CONSUMER_B;
			case OPERATOR -> UUID.randomUUID();
		};
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID accountId,
			AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private static void assertError(MvcResult result, int status, ErrorCode code) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(status);
		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		assertThat(result.getResponse().getContentAsString()).contains("\"code\":\"" + code.name() + "\"")
			.contains("\"message\":\"" + code.message() + "\"")
			.contains("\"requestId\":\"" + requestId + "\"")
			.contains("\"details\":{}");
	}

	private static Rule rule(HttpMethod method, String path, Set<AccountRole> allowed) {
		return rule(method, path, allowed, ErrorCode.FORBIDDEN);
	}

	private static Rule rule(HttpMethod method, String path, Set<AccountRole> allowed, ErrorCode deniedCode) {
		return new Rule(method, path, allowed, deniedCode);
	}

	record Rule(HttpMethod method, String path, Set<AccountRole> allowed, ErrorCode deniedCode) {

		@Override
		public String toString() {
			return this.method + " " + this.path;
		}

	}

	/**
	 * 명세 경로를 흉내 내는 테스트 전용 컨트롤러. 역할 확인을 통과하면 200을 돌려준다.
	 * 소유 확인 경로는 실제 API처럼 자원을 읽은 뒤 응답을 만들기 전에 {@link Ownership}으로 확인한다.
	 */
	@RestController
	static class StubController {

		private static final Map<UUID, UUID> PRODUCT_OWNERS = Map.of(PRODUCT_OF_B, COMPANY_B);

		private static final Map<UUID, UUID> ORDER_OWNERS = Map.of(ORDER_OF_B, CONSUMER_B);

		@RequestMapping({ "/api/v1/consumers/oauth/{provider}", "/api/v1/companies/bizno-check",
				"/api/v1/consumers/me", "/api/v1/consumers/me/profile", "/api/v1/categories",
				"/api/v1/categories/{categoryId}/price-stats", "/api/v1/idea-analyses", "/api/v1/product-images",
				"/api/v1/product-drafts", "/api/v1/product-drafts/{id}", "/api/v1/product-drafts/{id}/revisions",
				"/api/v1/product-drafts/{id}/submit", "/api/v1/intro-drafts", "/api/v1/product-image-generations",
				"/api/v1/operator/product-reviews",
				"/api/v1/operator/product-reviews/{id}", "/api/v1/operator/product-reviews/{id}/approve",
				"/api/v1/operator/product-reviews/{id}/reject", "/api/v1/company/products",
				"/api/v1/company/products/{id}", "/api/v1/company/products/{id}/insights", "/api/v1/products",
				"/api/v1/products/{id}", "/api/v1/virtual-orders", "/api/v1/virtual-orders/summary", "/api/v1/events", "/api/v1/ai-jobs/{jobId}",
				"/api/v1/world-cups", "/api/v1/world-cups/{id}", "/api/v1/world-cups/{id}/results",
				"/api/v1/company/world-cups", "/api/v1/company/world-cups/{id}/close",
				"/api/v1/unlisted" })
		Map<String, String> stub(HttpServletRequest request) {
			return Map.of("stub", "ok", "path", request.getRequestURI());
		}

		@GetMapping("/api/v1/company/products/{productId}/metrics")
		Map<String, Object> metrics(@PathVariable UUID productId,
				@AuthenticationPrincipal AuthenticatedAccount account) {
			UUID ownerCompanyId = PRODUCT_OWNERS.get(productId);
			if (ownerCompanyId == null) {
				throw new BusinessException(ErrorCode.NOT_FOUND);
			}
			// 응답을 만들기 전에 확인한다. URL·쿼리의 companyId는 쓰지 않는다.
			Ownership.requireOwnedBy(account, ownerCompanyId);
			return Map.of("productId", productId, "name", PRODUCT_OF_B_NAME, "views", 120);
		}

		@GetMapping("/api/v1/virtual-orders/{virtualOrderId}")
		Map<String, Object> order(@PathVariable UUID virtualOrderId,
				@AuthenticationPrincipal AuthenticatedAccount account) {
			UUID ownerConsumerId = ORDER_OWNERS.get(virtualOrderId);
			if (ownerConsumerId == null) {
				throw new BusinessException(ErrorCode.NOT_FOUND);
			}
			Ownership.requireOrderOwner(account, ownerConsumerId);
			return Map.of("virtualOrderId", virtualOrderId, "memo", ORDER_OF_B_MEMO);
		}

	}

}
