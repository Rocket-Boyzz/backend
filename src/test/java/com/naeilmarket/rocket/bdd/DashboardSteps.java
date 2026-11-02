package com.naeilmarket.rocket.bdd;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import io.cucumber.datatable.DataTable;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.dashboard.MetricsTestData;
import com.naeilmarket.rocket.dashboard.MetricsTestData.TestProduct;
import com.naeilmarket.rocket.support.MutableClock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 대시보드 지표(features/dashboard.feature) 문장의 연결 코드. 지표 API는 {@code GET /company/products/{productId}/metrics}다(ROC-134).
 *
 * <ul>
 * <li>기업(K)·상품(A)·소비자(C1) 이름은 시나리오 안에서만 쓰는 별칭이다. 행은 시나리오마다 새로 넣는다.</li>
 * <li>이벤트는 {@link MetricsTestData}로 {@code behaviorEvent}에 직접 넣는다. 발생 시각은 진열 다음 날 정오(KST)로, 운영 기간 안이다.</li>
 * <li>문장에 "오늘"이 없어, 진열일로부터 13일 뒤(운영 2주째)를 오늘로 두고 시계를 멈춘다. 운영 기간 끝(오늘)이 테스트를 실행한 날에 따라
 * 바뀌지 않게 하려는 것이다. 시나리오가 끝나면 시계를 되돌린다.</li>
 * <li>전환율 문장은 퍼센트("15%")로 말하고 응답은 0~1 비율이다. 응답 비율 × 100을 퍼센트 값과 비교한다(지표 정의 초안 6절, 15% =
 * 0.15 = 0.150).</li>
 * </ul>
 */
public class DashboardSteps {

	private static final String COMPANY_PRODUCTS = "/api/v1/company/products";

	private static final LocalTime LISTED_TIME = LocalTime.of(10, 0);

	private static final LocalTime NOON = LocalTime.NOON;

	private static final int OPERATING_DAYS_SO_FAR = 13;

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private MutableClock clock;

	private final Map<String, UUID> companies = new HashMap<>();

	private final Map<String, TestProduct> products = new HashMap<>();

	private final Map<String, UUID> consumers = new HashMap<>();

	/** "그중 ~명" 문장이 가리키는 고유 조회자와 고유 구매자(앞 문장이 만든 순서). */
	private final List<UUID> viewers = new ArrayList<>();

	private final List<UUID> buyers = new ArrayList<>();

	/** 지금까지 넣은 구매 이벤트 수. "가상 구매 이벤트는 모두 N건이다"가 모자란 만큼 더한다. */
	private int purchaseEvents;

	/** 별칭 없는 문장("그중 ~명")이 가리키는 상품: 마지막으로 이벤트를 넣은 상품. */
	private TestProduct currentProduct;

	private Instant eventTime;

	private MvcResult result;

	@After
	public void resetClock() {
		this.clock.reset();
	}

	@Given("기업 {word}의 상품 {word}가 {date}부터 진열 중이다")
	public void productListedSince(String company, String product, LocalDate listedDate) {
		MetricsTestData data = data();
		UUID companyId = this.companies.computeIfAbsent(company, (alias) -> data.insertCompany());
		this.products.put(product,
				data.insertListedProduct(companyId, MetricsTestData.kst(listedDate, LISTED_TIME)));
		this.eventTime = MetricsTestData.kst(listedDate.plusDays(1), NOON);
		this.clock.fixAt(MetricsTestData.kst(listedDate.plusDays(OPERATING_DAYS_SO_FAR), NOON));
	}

	@Given("상품 {word}에 다음 이벤트가 저장돼 있고")
	public void eventsStored(String product, DataTable table) {
		TestProduct target = product(product);
		for (Map<String, String> row : table.asMaps()) {
			UUID consumerId = this.consumers.computeIfAbsent(row.get("소비자"), (alias) -> data().insertConsumer());
			String eventType = row.get("이벤트 종류");
			int count = Integer.parseInt(row.get("횟수"));
			for (int i = 0; i < count; i++) {
				insertEvent(target, consumerId, eventType);
			}
		}
	}

	@Given("상품 {word}의 고유 조회자가 {int}명이고")
	public void uniqueViewers(String product, int count) {
		TestProduct target = product(product);
		for (int i = 0; i < count; i++) {
			UUID consumerId = data().insertConsumer();
			insertEvent(target, consumerId, "product_view");
			this.viewers.add(consumerId);
		}
	}

	@Given("그중 {int}명이 가상 구매를 했고")
	public void someViewersPurchased(int count) {
		assertThat(this.viewers).as("앞 문장이 만든 고유 조회자").hasSizeGreaterThanOrEqualTo(count);
		for (UUID consumerId : this.viewers.subList(0, count)) {
			insertEvent(this.currentProduct, consumerId, "virtual_purchase");
			this.buyers.add(consumerId);
		}
	}

	/** 앞 문장에서 이미 1번씩 샀으므로 모자란 횟수만 더한다. */
	@Given("그중 {int}명은 가상 구매를 {int}번 했다")
	public void someBuyersPurchasedRepeatedly(int count, int times) {
		assertThat(this.buyers).as("앞 문장이 만든 고유 구매자").hasSizeGreaterThanOrEqualTo(count);
		for (UUID consumerId : this.buyers.subList(0, count)) {
			for (int i = 1; i < times; i++) {
				insertEvent(this.currentProduct, consumerId, "virtual_purchase");
			}
		}
	}

	/** 앞 문장의 구매자가 돌아가며 다시 사서 구매 이벤트 합계를 맞춘다. 고유 구매자는 늘지 않는다. */
	@Given("가상 구매 이벤트는 모두 {int}건이다")
	public void purchaseEventsTotal(int total) {
		assertThat(this.buyers).as("앞 문장이 만든 고유 구매자").isNotEmpty();
		assertThat(total).as("이미 넣은 구매 이벤트 수 이상").isGreaterThanOrEqualTo(this.purchaseEvents);
		int extra = total - this.purchaseEvents;
		for (int i = 0; i < extra; i++) {
			insertEvent(this.currentProduct, this.buyers.get(i % this.buyers.size()), "virtual_purchase");
		}
	}

	/**
	 * 장바구니 담기를 조회도 구매도 하지 않은 새 소비자들이 1건씩 한다. 구현이 cart_add를 조회나 구매로 세면 고유 조회자·구매자가 늘어 전환율이
	 * 달라지게 하려는 것이다.
	 */
	@Given("장바구니 담기 이벤트가 {int}건 있다")
	public void cartAddEvents(int count) {
		assertThat(this.currentProduct).as("앞 문장이 이벤트를 넣은 상품").isNotNull();
		for (int i = 0; i < count; i++) {
			insertEvent(this.currentProduct, data().insertConsumer(), "cart_add");
		}
	}

	@When("기업 {word}가 상품 {word}의 대시보드를 조회하면")
	public void companyReadsDashboard(String company, String product) throws Exception {
		String token = this.tokens.issueAccessToken(company(company), AccountRole.COMPANY);
		this.result = this.mvc.perform(get(COMPANY_PRODUCTS + "/" + product(product).id() + "/metrics")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)).andReturn();
	}

	@Then("조회 수는 {int}이고 고유 조회자 수는 {int}이다")
	public void viewCounts(int views, int uniqueViewers) throws Exception {
		assertThat(core("views")).isEqualTo(views);
		assertThat(core("uniqueViewers")).isEqualTo(uniqueViewers);
	}

	@Then("가상 구매 수는 {int}이고 고유 가상 구매자 수는 {int}다")
	public void purchaseCounts(int purchases, int uniqueBuyers) throws Exception {
		assertThat(core("purchases")).isEqualTo(purchases);
		assertThat(core("uniqueBuyers")).isEqualTo(uniqueBuyers);
	}

	@Then("가상 구매 수는 {int}다")
	public void purchaseCount(int purchases) throws Exception {
		assertThat(core("purchases")).isEqualTo(purchases);
	}

	@Then("가상 구매 전환율은 {int}%다")
	public void conversionRatePercent(int percent) throws Exception {
		Object rate = JsonPath.read(okBody(), "$.conversionRate");
		assertThat(rate).as("conversionRate").isNotNull();
		BigDecimal actualPercent = new BigDecimal(rate.toString()).movePointRight(2);
		assertThat(actualPercent).isEqualByComparingTo(BigDecimal.valueOf(percent));
	}

	/** 응답 JSON의 모든 키를 훑어 이름에 cart가 들어간 키(cartAdds·cartAddRate 등)가 없는지 본다. */
	@Then("응답에 장바구니 관련 지표가 없다")
	public void noCartMetrics() throws Exception {
		List<String> keys = new ArrayList<>();
		collectKeys(JsonPath.parse(okBody()).json(), keys);
		assertThat(keys).as("응답 키").isNotEmpty();
		assertThat(keys).noneMatch((key) -> key.toLowerCase(Locale.ROOT).contains("cart"));
	}

	private void insertEvent(TestProduct product, UUID consumerId, String eventType) {
		this.currentProduct = product;
		if ("virtual_purchase".equals(eventType)) {
			data().purchase(product, consumerId, this.eventTime);
			this.purchaseEvents++;
			return;
		}
		data().event(product, consumerId, eventType, this.eventTime);
	}

	private int core(String key) throws Exception {
		return JsonPath.read(okBody(), "$.core." + key);
	}

	private String okBody() throws Exception {
		String body = this.result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(this.result.getResponse().getStatus()).as(body).isEqualTo(200);
		return body;
	}

	/** 모르는 별칭이면 null 토큰을 만들지 않고 여기서 바로 실패한다. */
	private UUID company(String alias) {
		assertThat(this.companies).as("배경이 준비한 기업 " + alias).containsKey(alias);
		return this.companies.get(alias);
	}

	private TestProduct product(String alias) {
		assertThat(this.products).as("배경이 준비한 상품 " + alias).containsKey(alias);
		return this.products.get(alias);
	}

	private MetricsTestData data() {
		return new MetricsTestData(this.jdbc);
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
