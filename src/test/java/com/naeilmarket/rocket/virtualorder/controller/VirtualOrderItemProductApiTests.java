package com.naeilmarket.rocket.virtualorder.controller;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ROC-309: 가상 주문 품목의 상품 대표 이미지 주소({@code imageUrl})와 진열 상태({@code productStatus})를 PostgreSQL
 * 17(Testcontainers)까지 거쳐 확인한다. 두 값은 주문 당시 스냅샷이 아니라 지금 상품의 값이다(공통 ADR-071 결정 8).
 *
 * <p>
 * 이미지 공개 주소 앞부분은 장보기 상품 API 테스트와 같이 끝에 {@code /}를 붙여 설정해, 장보기 응답과 같은 규칙으로 주소를
 * 만드는지 본다. 목록 조회가 품목 수만큼 쿼리를 늘리지 않는지는 이 테스트 스레드에서 준비한 JDBC 문장 수를 세어 확인한다.
 */
@SpringBootTest(properties = "rocket.storage.public-base-url=" + VirtualOrderItemProductApiTests.IMAGE_BASE_URL + "/")
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, VirtualOrderItemProductApiTests.StatementCounting.class })
class VirtualOrderItemProductApiTests {

	static final String IMAGE_BASE_URL = "https://cdn.test.example/images";

	private static final String VIRTUAL_ORDERS = "/api/v1/virtual-orders";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Test
	@DisplayName("ROC-309: 주문 생성·상세·목록의 품목마다 지금 대표 이미지 주소와 진열 상태가 있다")
	void itemsHaveImageUrlAndProductStatus() throws Exception {
		UUID consumerId = insertConsumer();
		int categoryId = insertCategory();
		UUID noodle = insertProduct(categoryId, "불맛 마라 비빔면", 4_500);
		UUID dumpling = insertProduct(categoryId, "새우 물만두", 6_900);

		String placed = placeOrder(consumerId, twoItemOrder(noodle, dumpling));
		String orderId = JsonPath.read(placed, "$.id");
		String detail = body(detail(consumerId, orderId));
		String listed = body(list(consumerId));

		List<String> expectedUrls = List.of(expectedImageUrl(noodle), expectedImageUrl(dumpling));
		for (String json : List.of(placed, detail)) {
			assertThat(JsonPath.<Map<String, Object>>read(json, "$.items[0]")).containsOnlyKeys("productId",
					"productName", "presentedPrice", "quantity", "imageUrl", "productStatus", "productType",
					"priceRating");
			assertThat(JsonPath.<List<String>>read(json, "$.items[*].imageUrl")).containsExactlyElementsOf(expectedUrls);
			assertThat(JsonPath.<List<String>>read(json, "$.items[*].productStatus")).containsExactly("listed",
					"listed");
		}
		assertThat(JsonPath.<List<String>>read(listed, "$.items[0].items[*].imageUrl"))
			.containsExactlyElementsOf(expectedUrls);
		assertThat(JsonPath.<List<String>>read(listed, "$.items[0].items[*].productStatus")).containsExactly("listed",
				"listed");
		assertThat(detail).isEqualTo(placed);
	}

	@Test
	@DisplayName("ROC-309: 주문 뒤 상품을 내리면(hidden) 이미지 주소는 그대로 나오고 productStatus는 hidden이다")
	void hiddenProductKeepsImageUrl() throws Exception {
		UUID consumerId = insertConsumer();
		int categoryId = insertCategory();
		UUID kept = insertProduct(categoryId, "보리차", 1_200);
		UUID hidden = insertProduct(categoryId, "옥수수차", 1_500);
		String orderId = JsonPath.read(placeOrder(consumerId, twoItemOrder(kept, hidden)), "$.id");

		this.jdbc.update("update product set status = 'hidden', \"hiddenAt\" = now() where id = ?", hidden);

		for (String json : List.of(body(detail(consumerId, orderId)), body(list(consumerId)))) {
			String items = json.contains("\"nextCursor\"") ? "$.items[0].items" : "$.items";
			assertThat(JsonPath.<List<String>>read(json, items + "[*].imageUrl"))
				.containsExactly(expectedImageUrl(kept), expectedImageUrl(hidden));
			assertThat(JsonPath.<List<String>>read(json, items + "[*].productStatus")).containsExactly("listed",
					"hidden");
			// 이름·가격은 여전히 주문 당시 스냅샷이다.
			assertThat(JsonPath.<List<String>>read(json, items + "[*].productName")).containsExactly("보리차", "옥수수차");
		}
	}

	@Test
	@DisplayName("ROC-309: 주문 뒤 대표 이미지를 바꾸면 주문 품목도 바꾼 지금 이미지 주소를 준다(주문 당시로 고정하지 않음)")
	void imageUrlFollowsCurrentMainImage() throws Exception {
		UUID consumerId = insertConsumer();
		UUID productId = insertProduct(insertCategory(), "보리차", 1_200);
		String orderId = JsonPath.read(placeOrder(consumerId, oneItemOrder(productId)), "$.id");
		String newKey = "test/" + UUID.randomUUID() + ".png";
		UUID newImage = insertImage(newKey);

		this.jdbc.update("update product set \"mainProductImageId\" = ? where id = ?", newImage, productId);

		assertThat((String) JsonPath.read(body(detail(consumerId, orderId)), "$.items[0].imageUrl"))
			.isEqualTo(IMAGE_BASE_URL + "/" + newKey);
	}

	@Test
	@DisplayName("ROC-309: 목록 조회의 SQL 수는 주문·품목 수와 무관하다(N+1 없음)")
	void listQueryCountDoesNotGrowWithItems() throws Exception {
		int categoryId = insertCategory();
		UUID small = insertConsumer();
		placeOrder(small, oneItemOrder(insertProduct(categoryId, "보리차", 1_200)));
		UUID large = insertConsumer();
		for (int order = 0; order < 3; order++) {
			placeOrder(large, twoItemOrder(insertProduct(categoryId, "보리차", 1_200),
					insertProduct(categoryId, "옥수수차", 1_500)));
		}

		int smallCount = countStatements(() -> assertList(list(small), 1));
		int largeCount = countStatements(() -> assertList(list(large), 6));

		// 세는 장치가 실제로 SQL을 세는지(0 == 0으로 통과하지 않는지)도 본다.
		assertThat(smallCount).isPositive();
		assertThat(largeCount).isEqualTo(smallCount);
	}

	// ===== 도우미 =====

	private static void assertList(MvcResult result, int itemCount) throws Exception {
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
		assertThat(JsonPath.<List<String>>read(body(result), "$.items[*].items[*].imageUrl")).hasSize(itemCount)
			.allSatisfy((url) -> assertThat(url).startsWith(IMAGE_BASE_URL + "/test/"));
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

	private String expectedImageUrl(UUID productId) {
		return IMAGE_BASE_URL + "/" + this.jdbc.queryForObject("""
				select i."storageKey" from product p join "productImage" i on i.id = p."mainProductImageId"
				where p.id = ?""", String.class, productId);
	}

	private MvcResult detail(UUID consumerId, String orderId) throws Exception {
		return this.mvc.perform(as(get(VIRTUAL_ORDERS + "/" + orderId), consumerId)).andReturn();
	}

	private MvcResult list(UUID consumerId) throws Exception {
		return this.mvc.perform(as(get(VIRTUAL_ORDERS), consumerId)).andReturn();
	}

	/** 새 Idempotency-Key로 주문하고 201 응답 본문을 돌려준다. */
	private String placeOrder(UUID consumerId, String body) throws Exception {
		MvcResult result = this.mvc
			.perform(as(post(VIRTUAL_ORDERS), consumerId).header(IdempotencyService.HEADER, "order-" + UUID.randomUUID())
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andReturn();
		assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(201);
		return body(result);
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, UUID consumerId) {
		return request.header(HttpHeaders.AUTHORIZATION,
				"Bearer " + this.tokens.issueAccessToken(consumerId, AccountRole.CONSUMER));
	}

	private static String oneItemOrder(UUID productId) {
		return """
				{"purchasePath":"direct","items":[{"productId":"%s","quantity":1}]}""".formatted(productId);
	}

	private static String twoItemOrder(UUID first, UUID second) {
		return """
				{"purchasePath":"cart","items":[{"productId":"%s","quantity":2},{"productId":"%s","quantity":1}]}"""
			.formatted(first, second);
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private UUID insertConsumer() {
		return this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender, status) values (?, '20대', '여', 'active') returning id""",
				UUID.class, "소비자-" + UUID.randomUUID());
	}

	/** 대분류(depth 1) 카테고리를 새로 넣는다. */
	private int insertCategory() {
		return this.jdbc.queryForObject(
				"insert into category (depth, name, \"naverCategoryCode\") values (1, ?, 'T-' || gen_random_uuid()) returning id",
				Integer.class, "카테고리-" + UUID.randomUUID());
	}

	private UUID insertImage(String storageKey) {
		return this.jdbc.queryForObject("""
				insert into "productImage" ("imageType", "storageKey", "mimeType", "byteSize")
				values ('internal', ?, 'image/png', 1) returning id""", UUID.class, storageKey);
	}

	/** 진열 중인 기존 상품(existing, 기업 없음) 한 행을 대표 이미지와 함께 넣는다. */
	private UUID insertProduct(int categoryId, String name, int price) {
		UUID imageId = insertImage("test/" + UUID.randomUUID() + ".png");
		return this.jdbc.queryForObject("""
				insert into product ("productType", "categoryId", name, price, "unitLabel", description,
				  "mainProductImageId", status)
				values ('existing', ?, ?, ?, '1개', '상품 설명', ?, 'listed') returning id""", UUID.class, categoryId,
				name, price, imageId);
	}

	@FunctionalInterface
	private interface ThrowingRunnable {

		void run() throws Exception;

	}

	/**
	 * 이 스레드에서 준비한 JDBC 문장({@code prepareStatement}·{@code createStatement}·{@code prepareCall}) 수를 센다.
	 * MockMvc 요청은 테스트 스레드에서 실행되므로 그 요청이 보낸 SQL 수가 된다. 세는 중이 아니면({@code COUNT}가 비었으면)
	 * 아무것도 하지 않는다.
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
