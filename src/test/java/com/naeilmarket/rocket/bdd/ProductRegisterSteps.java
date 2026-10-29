package com.naeilmarket.rocket.bdd;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 진열 요청과 운영자 승인(features/product-register.feature)의 연결 코드. 준비(기업·등록 건·심사 행, 요청)와 확인만 한다.
 * 기업 K·등록 건 D1은 시나리오마다 새로 만들어 다른 테스트 데이터와 섞이지 않게 한다.
 *
 * <p>
 * D1에 대한 이벤트 문장(TC-REG-007)도 여기에 둔다. 문장이 가리키는 D1의 상태를 이 클래스가 갖고 있고, 승인 전에는
 * 진열 상품(product) 행이 없어 D1을 가리킬 수 있는 id가 등록 건 id뿐이기 때문이다.
 */
public class ProductRegisterSteps {

	private static final String EVENTS = "/api/v1/events";

	private static final int REVISION_PRICE = 3000;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	private UUID companyId;

	/** 기업 K의 accessToken. 기업 API를 부르는 문장이 쓴다. */
	private String companyToken;

	private UUID draftId;

	private UUID revisionId;

	/** D1 상품으로 보낸 이벤트의 productId. 승인 전이라 등록 건 id다. */
	private UUID eventProductId;

	@Given("기업 K 계정으로 로그인해 있고")
	public void companyLoggedIn() {
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		this.companyId = this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values (?, ?, ?, 'unused')
				returning id
				""", UUID.class, "기업K-" + suffix, bizRegNo, "k_" + suffix);
		this.companyToken = this.tokens.issueAccessToken(this.companyId, AccountRole.COMPANY);
	}

	/** 수정본 1개(세부 카테고리·대표 이미지 포함)가 있는 draft 상태의 등록 건. */
	@Given("기업 K의 테스트 상품 등록 건 D1이 있다")
	public void draftExists() {
		int top = insertCategory(1, null);
		int leaf = insertCategory(3, insertCategory(2, top));
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/png', 1024) returning id
				""", UUID.class, this.companyId, "images/" + UUID.randomUUID() + ".png");
		this.draftId = this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath", status) values (?, 'direct', 'draft') returning id
				""", UUID.class, this.companyId);
		this.revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "companyDescription",
				   keywords, "mainProductImageId")
				values (?, 1, 'D1 그래놀라바', ?, ?, '120g', '기업이 쓴 상품 설명', array['그래놀라'], ?) returning id
				""", UUID.class, this.draftId, leaf, REVISION_PRICE, imageId);
		this.jdbc.update("update \"productDraft\" set \"latestProductRevisionId\" = ? where id = ?", this.revisionId,
				this.draftId);
	}

	/**
	 * 등록 건의 상태를 맞춘다. 지금은 pending(진열 요청 후 심사 대기)만 쓴다. 다른 값은 준비 방법을 정하지 않았으므로 바로 실패한다.
	 */
	@Given("D1의 상태가 {word}이고")
	public void draftStatus(String status) {
		if (!"pending".equals(status)) {
			throw new IllegalArgumentException("이 연결 코드가 준비하지 않는 등록 상태: " + status);
		}
		this.jdbc.update("""
				insert into "productReview" ("productDraftId", "productRevisionId", status) values (?, ?, 'pending')
				""", this.draftId, this.revisionId);
		this.jdbc.update("update \"productDraft\" set status = 'pending' where id = ?", this.draftId);
	}

	/**
	 * 승인 전에는 product 행이 없어 소비자 화면도 D1의 상품 id를 알 수 없다. 그래서 D1을 가리킬 수 있는 등록 건 id를 productId로
	 * 보낸다.
	 */
	@When("소비자가 D1 상품의 상세 조회 이벤트를 보내면")
	public void consumerSendsViewOfDraft() throws Exception {
		UUID consumerId = this.jdbc.queryForObject("""
				insert into consumer (nickname, "ageGroup", gender) values (?, '20대', '여') returning id
				""", UUID.class, "소비자-" + UUID.randomUUID().toString().substring(0, 8));
		this.eventProductId = this.draftId;
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", UUID.randomUUID().toString());
		event.put("eventType", "product_view");
		event.put("productId", this.eventProductId.toString());
		event.put("presentedPrice", REVISION_PRICE);
		event.put("occurredAt", Instant.now().toString());
		this.mvc
			.perform(post(EVENTS)
				.header(HttpHeaders.AUTHORIZATION,
						"Bearer " + this.tokens.issueAccessToken(consumerId, AccountRole.CONSUMER))
				.contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(Map.of("events", List.of(event)))))
			.andReturn();
	}

	@Then("D1 상품으로 저장된 이벤트는 {int}건이다")
	public void savedEventsOfDraft(int expected) {
		assertThat(this.jdbc.queryForObject("select count(*) from \"behaviorEvent\" where \"productId\" = ?",
				Integer.class, this.eventProductId))
			.isEqualTo(expected);
	}

	private int insertCategory(int depth, Integer parentId) {
		return this.jdbc.queryForObject("""
				insert into category (depth, "parentCategoryId", name) values (?, ?, ?) returning id
				""", Integer.class, depth, parentId, "카테고리-" + UUID.randomUUID());
	}

}
