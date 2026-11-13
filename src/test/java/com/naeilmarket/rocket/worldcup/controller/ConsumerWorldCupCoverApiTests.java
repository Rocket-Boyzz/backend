package com.naeilmarket.rocket.worldcup.controller;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-323 소비자 월드컵 목록 {@code GET /world-cups}의 대표 상품 2개 {@code coverProducts}를 PostgreSQL 17
 * (Testcontainers)까지 거쳐 확인한다(ADR 2026-11-12-consumer-world-cup-api "coverProducts").
 *
 * <p>
 * TC 시나리오 없음: ROC-323 — 월드컵 목록 대표 이미지.
 *
 * <p>
 * 대표 상품은 저장하지 않고 월드컵 id로 계산한다: 후보 중 {@code md5(월드컵 id 문자열 || 상품 id 문자열)}(16진 문자열, 문자 코드
 * 순) 오름차순 앞 2개, 같으면 상품 id 순이다. 테스트는 이 규칙을 Java로 다시 계산해 응답과 비교한다. 이미지 주소는 끝에 {@code /}를 붙여
 * 설정한 공개 주소로 장보기와 같은 규칙인지 본다. 쿼리 수는 이 테스트 스레드에서 준비한 JDBC 문장 수를 세어 확인한다(ROC-309와
 * 같은 방식).
 */
@SpringBootTest(properties = "rocket.storage.public-base-url=" + ConsumerWorldCupCoverApiTests.IMAGE_BASE_URL + "/")
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, ConsumerWorldCupCoverApiTests.StatementCounting.class })
class ConsumerWorldCupCoverApiTests extends WorldCupApiTestBase {

	static final String IMAGE_BASE_URL = "https://cdn.test.example/images";

	private static final String WORLD_CUPS = "/api/v1/world-cups";

	/** 요청마다 소비자를 새로 만들면 SQL 수가 달라질 수 있어, 한 소비자로 요청한다. */
	private UUID consumerId;

	@BeforeEach
	void startFromNoOpenWorldCup() {
		closeAllOpenWorldCups();
		this.consumerId = consumer();
	}

	@Test
	@DisplayName("ROC-323: 목록 항목마다 coverProducts 2개를 주고 각 항목은 id·name·imageUrl 세 필드뿐이다(BR-003)")
	void everyItemHasTwoCoverProductsWithOnlyThreeFields() throws Exception {
		Company company = company();
		String companyName = this.jdbc.queryForObject("select name from company where id = ?", String.class,
				company.id());
		List<UUID> cups = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			UUID cup = worldCup(company, "월드컵 " + i, i);
			addEightCandidates(company, cup);
			cups.add(cup);
		}

		String body = listBody("");

		List<Map<String, Object>> items = JsonPath.read(body, "$.items");
		assertThat(items).hasSize(3);
		for (Map<String, Object> item : items) {
			assertThat(item).containsOnlyKeys("id", "title", "description", "roundSize", "coverProducts");
			List<Map<String, Object>> covers = JsonPath.read(JsonPath.parse(item).jsonString(), "$.coverProducts");
			assertThat(covers).hasSize(2);
			for (Map<String, Object> cover : covers) {
				assertThat(cover).containsOnlyKeys("id", "name", "imageUrl");
				UUID productId = UUID.fromString((String) cover.get("id"));
				assertThat(cover.get("name")).isEqualTo(
						this.jdbc.queryForObject("select name from product where id = ?", String.class, productId));
				assertThat(cover.get("imageUrl")).isEqualTo(IMAGE_BASE_URL + "/" + existingStorageKey(productId));
			}
		}
		assertThat(body).doesNotContain(companyName)
			.doesNotContain("productType")
			.doesNotContain("upcoming")
			.doesNotContain("organizer")
			.doesNotContain("companyId")
			.doesNotContain("brand")
			.doesNotContain("기업이 쓴 상품 설명")
			.doesNotContain("price")
			.doesNotContain("unitLabel");
	}

	@Test
	@DisplayName("ROC-323: 두 상품은 그 월드컵의 후보이고, 월드컵 id 해시 순서(md5 오름차순, 같으면 상품 id)의 앞 2개를 그 순서대로 준다")
	void coverProductsAreFirstTwoByHashOrder() throws Exception {
		Company company = company();
		Map<UUID, List<UUID>> candidatesByCup = new LinkedHashMap<>();
		for (int i = 0; i < 5; i++) {
			UUID cup = worldCup(company, "월드컵 " + i, i);
			candidatesByCup.put(cup, addEightCandidates(company, cup));
		}

		String body = listBody("");

		Map<UUID, List<String>> actual = coverIdsByCup(body);
		assertThat(actual).hasSize(5);
		candidatesByCup.forEach((cup, candidates) -> {
			assertThat(candidates).containsAll(actual.get(cup).stream().map(UUID::fromString).toList());
			assertThat(actual.get(cup)).as("월드컵 %s", cup)
				.containsExactlyElementsOf(expectedCover(cup, candidates).stream().map(UUID::toString).toList());
		});
	}

	@Test
	@DisplayName("ROC-323: 같은 월드컵은 몇 번을 조회해도, 후보를 읽는 다른 호출 사이에도 같은 2개를 같은 순서로 준다")
	void sameWorldCupAlwaysGetsSameCoverProductsInSameOrder() throws Exception {
		Company company = company();
		for (int i = 0; i < 4; i++) {
			addEightCandidates(company, worldCup(company, "월드컵 " + i, i));
		}

		Map<UUID, List<String>> first = coverIdsByCup(listBody(""));
		for (int i = 0; i < 10; i++) {
			assertThat(coverIdsByCup(listBody(""))).isEqualTo(first);
		}
		// 대진 조회(무작위 섞기)나 한 건만 읽는 목록 조회가 끼어들어도 같다.
		first.keySet().forEach((cup) -> {
			try {
				this.mvc.perform(as(get(WORLD_CUPS + "/" + cup), this.consumerId, AccountRole.CONSUMER))
					.andExpect(status().isOk());
			}
			catch (Exception ex) {
				throw new IllegalStateException(ex);
			}
		});
		assertThat(coverIdsByCup(listBody("size=2"))).isEqualTo(subsetOf(first, 2));
	}

	@Test
	@DisplayName("ROC-323: 후보가 같은 월드컵이 여럿이어도 월드컵마다 다른 조합이 나올 수 있다(월드컵 id가 시드)")
	void differentWorldCupsWithSameCandidatesGetDifferentCombinations() throws Exception {
		Company company = company();
		List<UUID> products = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			products.add(upcoming(company, "공통 후보-" + i + "-" + UUID.randomUUID(), i));
		}
		for (int i = 0; i < 12; i++) {
			UUID cup = worldCup(company, "같은 후보 월드컵 " + i, i);
			products.forEach((product) -> addCandidate(cup, product));
		}

		Map<UUID, List<String>> actual = coverIdsByCup(listBody(""));

		assertThat(actual).hasSize(12);
		// 12개가 모두 같은 순서쌍(8개 중 순서 있는 2개 = 56가지)일 확률은 무시할 수 있다.
		assertThat(new HashSet<>(actual.values()).size()).isGreaterThan(1);
		actual.forEach((cup, cover) -> assertThat(cover)
			.containsExactlyElementsOf(expectedCover(cup, products).stream().map(UUID::toString).toList()));
	}

	@Test
	@DisplayName("ROC-323: 커서로 이어 읽은 페이지에서도 같은 월드컵은 같은 2개를 준다")
	void coverProductsAreSameAcrossCursorPages() throws Exception {
		Company company = company();
		for (int i = 0; i < 5; i++) {
			addEightCandidates(company, worldCup(company, "월드컵 " + i, i));
		}
		Map<UUID, List<String>> whole = coverIdsByCup(listBody(""));

		Map<UUID, List<String>> paged = new LinkedHashMap<>();
		String cursor = null;
		do {
			String body = listBody("size=2" + ((cursor != null) ? "&cursor=" + cursor : ""));
			paged.putAll(coverIdsByCup(body));
			cursor = JsonPath.read(body, "$.nextCursor");
		}
		while (cursor != null);

		assertThat(paged).hasSize(5).isEqualTo(whole);
	}

	@Test
	@DisplayName("ROC-323: 후보가 2개 미만인 월드컵은 있는 만큼만 준다(정상 데이터는 항상 8개)")
	void fewerThanTwoCandidatesGivesWhatExists() throws Exception {
		Company company = company();
		UUID none = worldCup(company, "후보 없음", 0);
		UUID one = worldCup(company, "후보 1개", 1);
		UUID onlyProduct = upcoming(company, "하나뿐인 후보-" + UUID.randomUUID(), 0);
		addCandidate(one, onlyProduct);

		Map<UUID, List<String>> actual = coverIdsByCup(listBody(""));

		assertThat(actual.get(none)).isEmpty();
		assertThat(actual.get(one)).containsExactly(onlyProduct.toString());
	}

	@Test
	@DisplayName("ROC-323: 후보 상품이 내려가(hidden) 있어도 대진과 같이 후보로 센다(조회는 상품 상태를 보지 않는다)")
	void hiddenCandidateCanBeCoverProduct() throws Exception {
		Company company = company();
		UUID cup = worldCup(company, "내려간 후보만 있는 월드컵", 0);
		UUID a = upcoming(company, "후보-A-" + UUID.randomUUID(), 0);
		UUID b = upcoming(company, "후보-B-" + UUID.randomUUID(), 1);
		addCandidate(cup, a);
		addCandidate(cup, b);
		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id in (?, ?)", a, b);

		assertThat(coverIdsByCup(listBody("")).get(cup))
			.containsExactlyElementsOf(expectedCover(cup, List.of(a, b)).stream().map(UUID::toString).toList());
	}

	@Test
	@DisplayName("ROC-323: 목록 조회의 SQL 수는 페이지의 월드컵 수와 무관하다(N+1 없음)")
	void listQueryCountDoesNotGrowWithWorldCups() throws Exception {
		Company company = company();
		for (int i = 0; i < 10; i++) {
			addEightCandidates(company, worldCup(company, "월드컵 " + i, i));
		}

		int oneCount = countStatements(() -> assertThat(ids(listBody("size=1"))).hasSize(1));
		int tenCount = countStatements(() -> assertThat(ids(listBody("size=10"))).hasSize(10));

		// 세는 장치가 실제로 SQL을 세는지(0 == 0으로 통과하지 않는지)도 본다.
		assertThat(oneCount).isPositive();
		assertThat(tenCount).isEqualTo(oneCount);
	}

	@Test
	@DisplayName("ROC-323: 대진 조회 응답에는 coverProducts가 없다(이번 범위는 목록만)")
	void detailHasNoCoverProducts() throws Exception {
		Company company = company();
		UUID cup = worldCup(company, "대진 월드컵", 0);
		addEightCandidates(company, cup);

		String body = body(this.mvc.perform(as(get(WORLD_CUPS + "/" + cup), this.consumerId, AccountRole.CONSUMER))
			.andExpect(status().isOk())
			.andReturn());

		assertThat((Map<String, Object>) JsonPath.read(body, "$")).doesNotContainKey("coverProducts");
	}

	// ===== 도우미 =====

	private String listBody(String query) throws Exception {
		return body(this.mvc
			.perform(as(get(WORLD_CUPS + (query.isEmpty() ? "" : "?" + query)), this.consumerId, AccountRole.CONSUMER))
			.andExpect(status().isOk())
			.andReturn());
	}

	/** 응답의 월드컵 id → coverProducts 상품 id(응답 순서). */
	private static Map<UUID, List<String>> coverIdsByCup(String body) {
		Map<UUID, List<String>> result = new LinkedHashMap<>();
		List<Map<String, Object>> items = JsonPath.read(body, "$.items");
		for (Map<String, Object> item : items) {
			List<String> ids = JsonPath.read(JsonPath.parse(item).jsonString(), "$.coverProducts[*].id");
			result.put(UUID.fromString((String) item.get("id")), ids);
		}
		return result;
	}

	private static Map<UUID, List<String>> subsetOf(Map<UUID, List<String>> all, int count) {
		Map<UUID, List<String>> subset = new LinkedHashMap<>();
		all.entrySet().stream().limit(count).forEach((entry) -> subset.put(entry.getKey(), entry.getValue()));
		return subset;
	}

	/** 규칙을 DB와 따로 Java로 다시 계산한다: md5 16진 문자열 오름차순(문자 코드 순), 같으면 상품 id, 앞 2개. */
	private static List<UUID> expectedCover(UUID worldCupId, List<UUID> candidates) {
		return candidates.stream()
			.sorted(Comparator.comparing((UUID product) -> md5Hex(worldCupId.toString() + product))
				.thenComparing(Comparator.naturalOrder()))
			.limit(2)
			.toList();
	}

	private static String md5Hex(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static int countStatements(ThrowingRunnable action) throws Exception {
		StatementCounting.COUNT.set(0);
		try {
			action.run();
			return StatementCounting.COUNT.get();
		}
		finally {
			StatementCounting.COUNT.remove();
		}
	}

	@FunctionalInterface
	private interface ThrowingRunnable {

		void run() throws Exception;

	}

	/**
	 * 이 스레드에서 준비한 JDBC 문장({@code prepareStatement}·{@code createStatement}·{@code prepareCall}) 수를 센다.
	 * MockMvc 요청은 테스트 스레드에서 실행되므로 그 요청이 보낸 SQL 수가 된다. 세는 중이 아니면({@code COUNT}가 비었으면)
	 * 아무것도 하지 않는다. ROC-309 {@code VirtualOrderItemProductApiTests}의 장치와 같다.
	 */
	@TestConfiguration(proxyBeanMethods = false)
	static class StatementCounting {

		static final ThreadLocal<Integer> COUNT = new ThreadLocal<>();

		@Bean
		static BeanPostProcessor countingDataSource() {
			return new BeanPostProcessor() {
				@Override
				public Object postProcessAfterInitialization(Object bean, String beanName) {
					if (bean instanceof DataSource dataSource && !(bean instanceof CountingDataSource)) {
						return new CountingDataSource(dataSource);
					}
					return bean;
				}
			};
		}

		static final class CountingDataSource extends DelegatingDataSource {

			CountingDataSource(DataSource target) {
				super(target);
			}

			@Override
			public Connection getConnection() throws SQLException {
				return counting(super.getConnection());
			}

			@Override
			public Connection getConnection(String username, String password) throws SQLException {
				return counting(super.getConnection(username, password));
			}

			private static Connection counting(Connection target) {
				return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
						new Class<?>[] { Connection.class }, (proxy, method, args) -> {
							String name = method.getName();
							Integer count = COUNT.get();
							if (count != null && (name.equals("prepareStatement") || name.equals("createStatement")
									|| name.equals("prepareCall"))) {
								COUNT.set(count + 1);
							}
							try {
								return method.invoke(target, args);
							}
							catch (InvocationTargetException ex) {
								throw ex.getCause();
							}
						});
			}

		}

	}

}
