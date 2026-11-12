package com.naeilmarket.rocket.worldcup.controller;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.product.service.CompanyProductService;
import com.naeilmarket.rocket.worldcup.service.CompanyWorldCupService;
import com.naeilmarket.rocket.worldcup.service.WorldCupAutoClose;
import com.naeilmarket.rocket.worldcup.service.WorldCupResultService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-299 후보 상품이 내려가면(hidden) 그 상품이 든 진행 중 월드컵을 같은 트랜잭션에서 닫는다(공통 ADR-070 결정 8·9, ADR
 * 2026-11-12-world-cup-auto-close)를 PostgreSQL 17(Testcontainers)까지 거쳐 확인한다. 상품을 내리는 경로는 기업의 상품 내리기
 * {@code PATCH /company/products/{productId}} 하나다.
 *
 * <p>
 * TC 시나리오 없음: ROC-299 — 후보 상품 내림 시 월드컵 자동 내림.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WorldCupAutoCloseApiTests extends WorldCupApiTestBase {

	private static final String COMPANY_PRODUCTS = "/api/v1/company/products/";

	private static final String CONSUMER_WORLD_CUPS = "/api/v1/world-cups";

	private static final String COMPANY_WORLD_CUPS = "/api/v1/company/world-cups";

	private static final String HIDDEN_BODY = "{\"status\":\"hidden\"}";

	private static final String OCCURRED_AT = "2026-11-12T05:58:10Z";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private CompanyProductService productService;

	@Autowired
	private CompanyWorldCupService companyWorldCupService;

	@Autowired
	private WorldCupResultService resultService;

	@Autowired
	private WorldCupAutoClose autoClose;

	@Autowired
	private PlatformTransactionManager transactionManager;

	// ===== 닫기 =====

	@Test
	@DisplayName("ROC-299: 후보 상품을 내리면 그 상품이 든 진행 중 월드컵이 closed가 되고 closedAt이 기록되며, 소비자 목록에서 빠지고 대진 조회는 404 WORLD_CUP_NOT_FOUND다")
	void hidingCandidateClosesOpenWorldCup() throws Exception {
		closeAllOpenWorldCups();
		Company company = company();
		Cup cup = cup(company);
		assertThat(ids(consumerList())).contains(cup.id().toString());
		consumerDetail(cup.id()).andExpect(status().isOk());

		MvcResult result = hide(company.id(), cup.products().get(3)).andExpect(status().isOk()).andReturn();

		// 응답 모양은 ROC-131 그대로다.
		Map<String, Object> response = JsonPath.read(body(result), "$");
		assertThat(response).containsOnlyKeys("id", "name", "price", "status", "listedAt", "productDraftId");
		assertThat((String) JsonPath.read(body(result), "$.status")).isEqualTo("hidden");
		assertThat(worldCupStatus(cup.id())).isEqualTo("closed");
		assertThat(closedAt(cup.id())).isNotNull();
		assertThat(ids(consumerList())).doesNotContain(cup.id().toString());
		assertError(consumerDetail(cup.id()).andReturn(), 404, "WORLD_CUP_NOT_FOUND");
		// 기업 목록에는 닫힘으로 남는다.
		String companyList = body(this.mvc
			.perform(as(get(COMPANY_WORLD_CUPS), company.id(), AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andReturn());
		assertThat((List<String>) JsonPath.read(companyList, "$.items[?(@.id=='" + cup.id() + "')].status"))
			.containsExactly("closed");
	}

	@Test
	@DisplayName("ROC-299: 후보가 아닌 상품을 내리면 진행 중 월드컵은 그대로 열려 있다")
	void hidingNonCandidateLeavesWorldCupOpen() throws Exception {
		Company company = company();
		Cup cup = cup(company);
		UUID other = upcoming(company, "후보 아님-" + UUID.randomUUID(), 20);

		hide(company.id(), other).andExpect(status().isOk());

		assertThat(productStatus(other)).isEqualTo("hidden");
		assertThat(worldCupStatus(cup.id())).isEqualTo("open");
		assertThat(closedAt(cup.id())).isNull();
	}

	@Test
	@DisplayName("ROC-299: 후보 상품을 내리면 다른 기업이 연 월드컵도 닫히고, 그 상품이 없는 같은 기업의 월드컵은 열려 있다")
	void closesWorldCupsOfOtherCompanies() throws Exception {
		Company owner = company();
		Company other = company();
		Company third = company();
		UUID product = upcoming(owner, "공유 후보-" + UUID.randomUUID(), 0);
		UUID ownerCup = cupContaining(owner, product);
		UUID otherCompanyCup = cupContaining(other, product);
		UUID thirdCompanyCup = cupContaining(third, product);
		UUID untouchedCup = cup(owner).id();

		hide(owner.id(), product).andExpect(status().isOk());

		assertThat(worldCupStatus(ownerCup)).isEqualTo("closed");
		assertThat(worldCupStatus(otherCompanyCup)).isEqualTo("closed");
		assertThat(worldCupStatus(thirdCompanyCup)).isEqualTo("closed");
		assertThat(closedAt(otherCompanyCup)).isNotNull();
		assertThat(closedAt(thirdCompanyCup)).isNotNull();
		assertThat(worldCupStatus(untouchedCup)).isEqualTo("open");
	}

	@Test
	@DisplayName("ROC-299: 한 상품이 여러 월드컵의 후보이면 진행 중인 월드컵이 모두 닫히고 다른 후보만 가진 월드컵은 열려 있다")
	void closesEveryWorldCupContainingTheProduct() throws Exception {
		Company company = company();
		UUID product = upcoming(company, "여러 월드컵 후보-" + UUID.randomUUID(), 0);
		List<UUID> cups = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			cups.add(cupContaining(company, product));
		}
		UUID unrelated = cup(company).id();

		hide(company.id(), product).andExpect(status().isOk());

		for (UUID cup : cups) {
			assertThat(worldCupStatus(cup)).isEqualTo("closed");
			assertThat(closedAt(cup)).isNotNull();
		}
		assertThat(worldCupStatus(unrelated)).isEqualTo("open");
	}

	@Test
	@DisplayName("ROC-299: 이미 닫힌 월드컵의 closedAt은 그대로이고, 같은 상품이 든 진행 중 월드컵만 새로 닫힌다")
	void keepsClosedAtOfAlreadyClosedWorldCup() throws Exception {
		Company company = company();
		UUID product = upcoming(company, "닫힌 월드컵 후보-" + UUID.randomUUID(), 0);
		Instant earlier = Instant.parse("2026-11-02T03:04:05Z");
		UUID closed = closedWorldCup(company, "이미 닫힘", 1, earlier);
		addCandidate(closed, product);
		UUID open = cupContaining(company, product);

		hide(company.id(), product).andExpect(status().isOk());

		assertThat(worldCupStatus(closed)).isEqualTo("closed");
		assertThat(closedAt(closed)).isEqualTo(earlier);
		assertThat(worldCupStatus(open)).isEqualTo("closed");
		assertThat(closedAt(open)).isAfter(earlier);
	}

	@Test
	@DisplayName("ROC-299: 후보 상품을 내린 뒤 우승 결과를 제출하면 409 WORLD_CUP_CLOSED이고 저장되지 않는다")
	void resultSubmitAfterHideIsConflict() throws Exception {
		Company company = company();
		Cup cup = cup(company);
		hide(company.id(), cup.products().get(0)).andExpect(status().isOk());
		UUID resultId = UUID.randomUUID();

		MvcResult result = submit(consumer(), cup.id(), resultId, cup.products().get(5)).andReturn();

		assertError(result, 409, "WORLD_CUP_CLOSED");
		assertThat(resultCount(resultId)).isZero();
	}

	@Test
	@DisplayName("ROC-299: 후보 상품을 내려 월드컵이 닫혀도 모인 우승 결과는 보관되고 소비자·기업 랭킹은 200으로 계속 조회된다")
	void rankingStaysAvailableAndResultsAreKept() throws Exception {
		Company company = company();
		Cup cup = cup(company);
		addResult(cup.id(), cup.products().get(1));
		addResult(cup.id(), cup.products().get(1));
		addResult(cup.id(), cup.products().get(6));

		hide(company.id(), cup.products().get(1)).andExpect(status().isOk());

		assertThat(worldCupStatus(cup.id())).isEqualTo("closed");
		assertThat(this.jdbc.queryForObject("select count(*) from \"worldCupResult\" where \"worldCupId\" = ?",
				Integer.class, cup.id()))
			.isEqualTo(3);
		String consumer = body(this.mvc
			.perform(as(get(CONSUMER_WORLD_CUPS + "/" + cup.id() + "/ranking"), consumer(), AccountRole.CONSUMER))
			.andExpect(status().isOk())
			.andReturn());
		String owner = body(this.mvc
			.perform(as(get(COMPANY_WORLD_CUPS + "/" + cup.id() + "/ranking"), company.id(), AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andReturn());
		for (String ranking : List.of(consumer, owner)) {
			assertThat((Integer) JsonPath.read(ranking, "$.completedCount")).isEqualTo(3);
			assertThat((List<?>) JsonPath.read(ranking, "$.items")).hasSize(8);
			assertThat((Integer) JsonPath.read(ranking, "$.items[0].winCount")).isEqualTo(2);
		}
	}

	// ===== 내리지 못한 요청은 월드컵을 건드리지 않는다 =====

	@Test
	@DisplayName("ROC-299: 내리기가 거절되면(다른 기업 403, 없는 상품 404, 잘못된 status 400) 월드컵은 열려 있고 상품은 진열 중이다")
	void rejectedHideLeavesWorldCupOpen() throws Exception {
		Company company = company();
		Company intruder = company();
		Cup cup = cup(company);
		UUID product = cup.products().get(2);

		assertError(hide(intruder.id(), product).andReturn(), 403, "FORBIDDEN_COMPANY");
		assertError(hide(company.id(), UUID.randomUUID()).andReturn(), 404, "PRODUCT_NOT_FOUND");
		assertError(this.mvc
			.perform(as(patch(COMPANY_PRODUCTS + product).contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"listed\"}"), company.id(), AccountRole.COMPANY))
			.andReturn(), 400, "INVALID_STATUS");

		assertThat(productStatus(product)).isEqualTo("listed");
		assertThat(worldCupStatus(cup.id())).isEqualTo("open");
		assertThat(closedAt(cup.id())).isNull();
	}

	// ===== 다시 진열 =====

	@Test
	@DisplayName("ROC-299: 내린 상품을 다시 진열해도 닫힌 월드컵은 다시 열리지 않는다. 월드컵을 되살리는 코드가 없음을 확인하는 보호 테스트다(다시 진열하는 API도 없어 DB에서 되돌린다)")
	void relistingDoesNotReopenWorldCup() throws Exception {
		Company company = company();
		Cup cup = cup(company);
		hide(company.id(), cup.products().get(0)).andExpect(status().isOk());
		Instant closedAt = closedAt(cup.id());

		// 다시 진열하는 API가 없어 DB에서 직접 되돌린다(V6 CHECK에 맞춰 hiddenAt도 비운다).
		this.jdbc.update("update product set status = 'listed', \"hiddenAt\" = null where id = ?",
				cup.products().get(0));

		assertThat(productStatus(cup.products().get(0))).isEqualTo("listed");
		assertThat(worldCupStatus(cup.id())).isEqualTo("closed");
		assertThat(closedAt(cup.id())).isEqualTo(closedAt);
		assertError(consumerDetail(cup.id()).andReturn(), 404, "WORLD_CUP_NOT_FOUND");
	}

	@Test
	@DisplayName("ROC-299: 이미 내린 상품을 다시 내려도 응답은 같고, 그 상품이 든 채 열려 있는 월드컵이 남아 있으면 이때 닫는다")
	void hidingAgainClosesLeftoverOpenWorldCup() throws Exception {
		Company company = company();
		UUID product = hiddenUpcoming(company, "이미 내림-" + UUID.randomUUID());
		UUID leftover = cupContaining(company, product);
		OffsetDateTime firstHiddenAt = hiddenAt(product);
		assertThat(firstHiddenAt).isNotNull();

		MvcResult result = hide(company.id(), product).andExpect(status().isOk()).andReturn();

		// 응답 모양과 값은 처음 내릴 때와 같다.
		assertThat((Map<String, Object>) JsonPath.read(body(result), "$"))
			.containsOnlyKeys("id", "name", "price", "status", "listedAt", "productDraftId");
		assertThat((String) JsonPath.read(body(result), "$.id")).isEqualTo(product.toString());
		assertThat((String) JsonPath.read(body(result), "$.status")).isEqualTo("hidden");
		assertThat(worldCupStatus(leftover)).isEqualTo("closed");
		assertThat(closedAt(leftover)).isNotNull();
		// 이미 내린 상품의 hiddenAt은 처음 시각 그대로다(ROC-178).
		assertThat(hiddenAt(product)).isEqualTo(firstHiddenAt);
	}

	@Test
	@DisplayName("ROC-299: 월드컵을 닫은 시각 closedAt은 상품을 내린 시각 hiddenAt과 같은 시계(clock_timestamp)로 매겨 hiddenAt보다 앞서지 않는다")
	void closedAtIsNotBeforeHiddenAt() throws Exception {
		Company company = company();
		Cup cup = cup(company);

		hide(company.id(), cup.products().get(0)).andExpect(status().isOk());

		// 트랜잭션 시작 시각(now())으로 닫으면 hiddenAt보다 앞선다.
		assertThat(closedAt(cup.id())).isAfterOrEqualTo(hiddenAt(cup.products().get(0)).toInstant());
	}

	// ===== 동시성 =====

	@Test
	@DisplayName("ROC-299: 우승 결과를 저장하는 중(커밋 전)에 상품을 내리면 내리기는 저장이 끝나기를 기다리고, 결과는 월드컵이 닫히기 전에 저장된다")
	void hideWaitsForSaveInProgress() throws Exception {
		Company company = company();
		Cup cup = cup(company);
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		AuthenticatedAccount account = new AuthenticatedAccount(consumerId, AccountRole.CONSUMER);
		JsonNode request = JSON.readTree(resultJson(resultId, cup.products().get(4)));
		TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
		CountDownLatch saved = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> saver = executor.submit(() -> tx.executeWithoutResult((status) -> {
				this.resultService.submit(account, cup.id().toString(), request);
				saved.countDown();
				awaitQuietly(commit);
			}));
			assertThat(saved.await(10, TimeUnit.SECONDS)).isTrue();

			Future<MvcResult> hider = executor.submit(() -> hide(company.id(), cup.products().get(0)).andReturn());

			assertThatThrownBy(() -> hider.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
			assertThat(worldCupStatus(cup.id())).isEqualTo("open");

			commit.countDown();
			saver.get(10, TimeUnit.SECONDS);
			assertThat(hider.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
			assertThat(worldCupStatus(cup.id())).isEqualTo("closed");
			assertThat(resultCount(resultId)).isEqualTo(1);
			Instant receivedAt = this.jdbc
				.queryForObject("select \"receivedAt\" from \"worldCupResult\" where id = ?", OffsetDateTime.class,
						resultId)
				.toInstant();
			assertThat(receivedAt).isBeforeOrEqualTo(closedAt(cup.id()));
		}
		finally {
			commit.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-299: 상품을 내리는 중(커밋 전)에 들어온 우승 결과는 내리기가 끝나기를 기다렸다가 409 WORLD_CUP_CLOSED이고 저장되지 않는다")
	void saveWaitsForHideInProgress() throws Exception {
		Company company = company();
		Cup cup = cup(company);
		UUID consumerId = consumer();
		UUID resultId = UUID.randomUUID();
		AuthenticatedAccount account = new AuthenticatedAccount(company.id(), AccountRole.COMPANY);
		JsonNode hidden = JSON.readTree(HIDDEN_BODY);
		TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
		CountDownLatch hiding = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> hider = executor.submit(() -> tx.executeWithoutResult((status) -> {
				this.productService.hide(account, cup.products().get(0), hidden);
				hiding.countDown();
				awaitQuietly(commit);
			}));
			assertThat(hiding.await(10, TimeUnit.SECONDS)).isTrue();

			Future<MvcResult> saver = executor
				.submit(() -> submit(consumerId, cup.id(), resultId, cup.products().get(4)).andReturn());

			assertThatThrownBy(() -> saver.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

			commit.countDown();
			hider.get(10, TimeUnit.SECONDS);
			assertError(saver.get(10, TimeUnit.SECONDS), 409, "WORLD_CUP_CLOSED");
			assertThat(resultCount(resultId)).isZero();
		}
		finally {
			commit.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-299: 상품을 내리는 중(커밋 전)에 그 상품으로 월드컵을 만들면 내리기가 끝나기를 기다렸다가 400 INVALID_WORLD_CUP_CANDIDATE(PRODUCT_NOT_AVAILABLE)이고 월드컵은 생기지 않는다")
	void createWaitsForHideInProgress() throws Exception {
		Company company = company();
		List<UUID> products = ownProducts(company);
		AuthenticatedAccount account = new AuthenticatedAccount(company.id(), AccountRole.COMPANY);
		JsonNode hidden = JSON.readTree(HIDDEN_BODY);
		TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
		CountDownLatch hiding = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);
		int before = worldCupCount(company.id());

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> hider = executor.submit(() -> tx.executeWithoutResult((status) -> {
				this.productService.hide(account, products.get(0), hidden);
				hiding.countDown();
				awaitQuietly(commit);
			}));
			assertThat(hiding.await(10, TimeUnit.SECONDS)).isTrue();

			Future<MvcResult> creator = executor.submit(() -> create(company.id(), products).andReturn());

			// 잠금이 없으면 "진열 중"으로 읽은 채 월드컵을 만들어 내려간 상품이 든 열린 월드컵이 생긴다.
			assertThatThrownBy(() -> creator.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

			commit.countDown();
			hider.get(10, TimeUnit.SECONDS);
			MvcResult result = creator.get(10, TimeUnit.SECONDS);
			assertError(result, 400, "INVALID_WORLD_CUP_CANDIDATE");
			assertThat((String) JsonPath.read(body(result), "$.error.details.reason")).isEqualTo("PRODUCT_NOT_AVAILABLE");
			assertThat(worldCupCount(company.id())).isEqualTo(before);
		}
		finally {
			commit.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-299: 월드컵을 만드는 중(커밋 전)에 그 후보 상품을 내리면 내리기는 만들기가 끝나기를 기다렸다가 새 월드컵도 닫는다")
	void hideWaitsForCreateInProgressAndClosesNewWorldCup() throws Exception {
		Company company = company();
		List<UUID> products = ownProducts(company);
		AuthenticatedAccount account = new AuthenticatedAccount(company.id(), AccountRole.COMPANY);
		JsonNode request = JSON.readTree(createJson(products));
		TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
		CountDownLatch creating = new CountDownLatch(1);
		CountDownLatch commit = new CountDownLatch(1);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<UUID> creator = executor.submit(() -> tx.execute((status) -> {
				UUID id = this.companyWorldCupService.create(account, request, () -> UUID.randomUUID().toString())
					.id();
				creating.countDown();
				awaitQuietly(commit);
				return id;
			}));
			assertThat(creating.await(10, TimeUnit.SECONDS)).isTrue();

			Future<MvcResult> hider = executor.submit(() -> hide(company.id(), products.get(7)).andReturn());

			// 잠금이 없으면 내리기가 아직 보이지 않는 후보를 못 보고 지나가, 커밋된 새 월드컵이 열린 채로 남는다.
			assertThatThrownBy(() -> hider.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

			commit.countDown();
			UUID created = creator.get(10, TimeUnit.SECONDS);
			assertThat(hider.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
			assertThat(worldCupStatus(created)).isEqualTo("closed");
			assertThat(closedAt(created)).isNotNull();
		}
		finally {
			commit.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-299: 같은 월드컵에 든 두 상품을 동시에 내려도 교착 없이 둘 다 200이고 월드컵은 모두 닫힌다")
	void concurrentHidesOfProductsInSameWorldCupsFinish() throws Exception {
		Company company = company();
		UUID first = upcoming(company, "동시 내리기 A-" + UUID.randomUUID(), 0);
		UUID second = upcoming(company, "동시 내리기 B-" + UUID.randomUUID(), 1);
		List<UUID> cups = new ArrayList<>();
		for (int i = 0; i < 25; i++) {
			UUID cupId = cupContaining(company, first);
			addCandidate(cupId, second);
			cups.add(cupId);
		}
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			List<Future<MvcResult>> hides = new ArrayList<>();
			for (UUID product : List.of(first, second)) {
				hides.add(executor.submit(() -> {
					ready.countDown();
					awaitQuietly(start);
					return hide(company.id(), product).andReturn();
				}));
			}
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			start.countDown();

			for (Future<MvcResult> hide : hides) {
				assertThat(hide.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
			}
		}
		finally {
			start.countDown();
			executor.shutdownNow();
		}
		for (UUID cup : cups) {
			assertThat(worldCupStatus(cup)).isEqualTo("closed");
		}
	}

	// ===== 잠금 순서(결정적) =====

	@Test
	@DisplayName("ROC-299: 상품을 내릴 때 월드컵 행을 id 오름차순으로 잠근다: 가장 큰 id의 월드컵이 막혀 있으면 내리기는 그 앞의 월드컵을 모두 쥔 채 기다린다")
	void hideLocksWorldCupsInIdOrder() throws Exception {
		Company company = company();
		UUID product = upcoming(company, "잠금 순서 후보-" + UUID.randomUUID(), 0);
		List<UUID> cups = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			UUID cupId = worldCup(company, "잠금 순서 월드컵-" + i, i);
			addCandidate(cupId, product);
			cups.add(cupId);
		}
		List<UUID> sorted = sortedByDatabase("\"worldCup\"", cups);
		UUID last = sorted.get(sorted.size() - 1);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			// 가장 큰 id의 월드컵을 먼저 쥐어 내리기를 거기서 멈추게 한다.
			Future<?> holder = holdRowLock(executor, "\"worldCup\"", last, locked, release);
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

			Future<MvcResult> hider = executor.submit(() -> hide(company.id(), product).andReturn());

			// 내리기가 id 순으로 잠갔다면 막힌 월드컵 앞의 7개를 이미 쥐고 있어 다른 연결이 nowait로 잠글 수 없다.
			for (UUID earlier : sorted.subList(0, sorted.size() - 1)) {
				awaitLockedByAnother("\"worldCup\"", earlier);
			}
			assertThat(hider.isDone()).isFalse();

			release.countDown();
			holder.get(10, TimeUnit.SECONDS);
			assertThat(hider.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
			for (UUID cup : cups) {
				assertThat(worldCupStatus(cup)).isEqualTo("closed");
			}
		}
		finally {
			release.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("ROC-299: 월드컵을 만들 때 후보 상품 행을 id 오름차순으로 잠근다: 가장 큰 id의 상품이 막혀 있으면 등록은 그 앞의 상품을 모두 쥔 채 기다린다")
	void createLocksProductsInIdOrder() throws Exception {
		Company company = company();
		List<UUID> products = ownProducts(company);
		List<UUID> sorted = sortedByDatabase("product", products);
		UUID last = sorted.get(sorted.size() - 1);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<?> holder = holdRowLock(executor, "product", last, locked, release);
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

			Future<MvcResult> creator = executor.submit(() -> create(company.id(), products).andReturn());

			for (UUID earlier : sorted.subList(0, sorted.size() - 1)) {
				awaitLockedByAnother("product", earlier);
			}
			assertThat(creator.isDone()).isFalse();

			release.countDown();
			holder.get(10, TimeUnit.SECONDS);
			assertThat(creator.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
		}
		finally {
			release.countDown();
			executor.shutdownNow();
		}
	}

	// ===== 자동 닫기 서비스 =====

	@Test
	@DisplayName("ROC-299: 기존 상품(기업과 연결되지 않음)이 든 여러 기업의 월드컵도 모두 닫는다. 기존 상품을 내리는 API는 아직 없어 서비스를 직접 부른다")
	void closesAllCompaniesWorldCupsForSharedExistingProduct() {
		Company first = company();
		Company second = company();
		Company third = company();
		UUID product = existing("공유 기존 상품-" + UUID.randomUUID(), 0);
		UUID firstCup = worldCup(first, "첫째 기업 월드컵", 1);
		UUID secondCup = worldCup(second, "둘째 기업 월드컵", 2);
		UUID thirdCup = worldCup(third, "셋째 기업 월드컵", 3);
		UUID unrelated = worldCup(first, "상관없는 월드컵", 4);
		for (UUID cup : List.of(firstCup, secondCup, thirdCup)) {
			addCandidate(cup, product);
		}

		Integer closed = new TransactionTemplate(this.transactionManager)
			.execute((status) -> this.autoClose.closeOpenContaining(product));

		assertThat(closed).isEqualTo(3);
		for (UUID cup : List.of(firstCup, secondCup, thirdCup)) {
			assertThat(worldCupStatus(cup)).isEqualTo("closed");
			assertThat(closedAt(cup)).isNotNull();
		}
		assertThat(worldCupStatus(unrelated)).isEqualTo("open");
		// 같은 상품으로 다시 불러도 이미 닫힌 월드컵은 건드리지 않는다.
		Instant firstClosedAt = closedAt(firstCup);
		Integer again = new TransactionTemplate(this.transactionManager)
			.execute((status) -> this.autoClose.closeOpenContaining(product));
		assertThat(again).isZero();
		assertThat(closedAt(firstCup)).isEqualTo(firstClosedAt);
	}

	@Test
	@DisplayName("ROC-299: 트랜잭션 밖에서 부르면 오류이고, 내리는 트랜잭션이 롤백되면 월드컵 닫기도 함께 롤백된다")
	void closeIsPartOfTheHideTransaction() throws Exception {
		Company company = company();
		Cup cup = cup(company);
		AuthenticatedAccount account = new AuthenticatedAccount(company.id(), AccountRole.COMPANY);
		JsonNode hidden = JSON.readTree(HIDDEN_BODY);

		assertThatThrownBy(() -> this.autoClose.closeOpenContaining(cup.products().get(0)))
			.isInstanceOf(IllegalTransactionStateException.class);

		new TransactionTemplate(this.transactionManager).executeWithoutResult((status) -> {
			this.productService.hide(account, cup.products().get(0), hidden);
			// 같은 트랜잭션 안에서는 이미 닫혀 보인다.
			assertThat(worldCupStatus(cup.id())).isEqualTo("closed");
			status.setRollbackOnly();
		});

		assertThat(productStatus(cup.products().get(0))).isEqualTo("listed");
		assertThat(worldCupStatus(cup.id())).isEqualTo("open");
		assertThat(closedAt(cup.id())).isNull();
	}

	// ===== 도우미 =====

	private ResultActions hide(UUID companyId, UUID productId) throws Exception {
		return this.mvc.perform(as(patch(COMPANY_PRODUCTS + productId).contentType(MediaType.APPLICATION_JSON)
			.content(HIDDEN_BODY), companyId, AccountRole.COMPANY));
	}

	private String consumerList() throws Exception {
		return body(this.mvc
			.perform(as(get(CONSUMER_WORLD_CUPS + "?size=100"), consumer(), AccountRole.CONSUMER))
			.andExpect(status().isOk())
			.andReturn());
	}

	private ResultActions consumerDetail(UUID worldCupId) throws Exception {
		return this.mvc.perform(as(get(CONSUMER_WORLD_CUPS + "/" + worldCupId), consumer(), AccountRole.CONSUMER));
	}

	private ResultActions submit(UUID consumerId, UUID worldCupId, UUID resultId, UUID winnerProductId)
			throws Exception {
		return this.mvc.perform(as(post(CONSUMER_WORLD_CUPS + "/" + worldCupId + "/results")
			.contentType(MediaType.APPLICATION_JSON)
			.content(resultJson(resultId, winnerProductId)), consumerId, AccountRole.CONSUMER));
	}

	private static String resultJson(UUID resultId, UUID winnerProductId) {
		return JSON.writeValueAsString(
				Map.of("id", resultId.toString(), "winnerProductId", winnerProductId.toString(), "occurredAt",
						OCCURRED_AT));
	}

	private ResultActions create(UUID companyId, List<UUID> productIds) throws Exception {
		return this.mvc.perform(as(post(COMPANY_WORLD_CUPS), companyId, AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.header("Idempotency-Key", UUID.randomUUID().toString())
			.content(createJson(productIds)));
	}

	private static String createJson(List<UUID> productIds) {
		return JSON.writeValueAsString(Map.of("title", "월드컵", "productIds", productIds));
	}

	/** 자사 테스트 상품 8개(월드컵 후보로 쓸 수 있는 진열 중 상품). */
	private List<UUID> ownProducts(Company company) {
		List<UUID> products = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			products.add(upcoming(company, "등록용 후보-" + i + "-" + UUID.randomUUID(), i));
		}
		return products;
	}

	/** 자사 테스트 상품 8개를 후보로 가진 진행 중 월드컵. */
	private Cup cup(Company company) {
		UUID cupId = worldCup(company, "진행 중 월드컵", 0);
		return new Cup(cupId, addEightCandidates(company, cupId));
	}

	/** 주어진 상품과 새 상품 7개를 후보로 가진 진행 중 월드컵. */
	private UUID cupContaining(Company company, UUID product) {
		UUID cupId = worldCup(company, "진행 중 월드컵", 0);
		addCandidate(cupId, product);
		for (int i = 0; i < 7; i++) {
			addCandidate(cupId, upcoming(company, "함께 든 후보-" + i + "-" + UUID.randomUUID(), i));
		}
		return cupId;
	}

	/** Postgres의 uuid 정렬(바이트 순)로 id를 오름차순 정렬한다. 자바 {@code UUID.compareTo}는 부호 있는 비교라 다르다. */
	private List<UUID> sortedByDatabase(String table, List<UUID> ids) {
		return this.jdbc.queryForList("select id from " + table + " where id = any(?) order by id", UUID.class,
				(Object) ids.toArray(UUID[]::new));
	}

	/** 별도 트랜잭션에서 행을 {@code FOR UPDATE}로 쥐고 {@code release}가 열릴 때까지 커밋하지 않는다. */
	private Future<?> holdRowLock(ExecutorService executor, String table, UUID id, CountDownLatch locked,
			CountDownLatch release) {
		TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
		return executor.submit(() -> tx.executeWithoutResult((status) -> {
			this.jdbc.queryForObject("select id from " + table + " where id = ? for update", UUID.class, id);
			locked.countDown();
			awaitQuietly(release);
		}));
	}

	/**
	 * 다른 연결이 이 행을 쥐고 있을 때까지(별도 연결의 {@code FOR UPDATE NOWAIT}가 실패할 때까지) 기다린다. 10초 안에 쥐지 않으면
	 * 실패한다. 쥐고 있지 않으면 이 확인이 잠깐 잠그고 바로 놓는다.
	 */
	private void awaitLockedByAnother(String table, UUID id) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (System.nanoTime() < deadline) {
			try {
				this.jdbc.queryForObject("select id from " + table + " where id = ? for update nowait", UUID.class,
						id);
			}
			catch (UncategorizedSQLException ex) {
				// 55P03 lock_not_available: NOWAIT가 다른 연결이 쥔 행을 만났다. 다른 오류는 그대로 던진다.
				if (!"55P03".equals(ex.getSQLException().getSQLState())) {
					throw ex;
				}
				return;
			}
			Thread.sleep(100);
		}
		throw new AssertionError(table + " 행 " + id + "을 다른 요청이 쥐고 있지 않다");
	}

	private OffsetDateTime hiddenAt(UUID productId) {
		return this.jdbc.queryForObject("select \"hiddenAt\" from product where id = ?", OffsetDateTime.class,
				productId);
	}

	private String worldCupStatus(UUID worldCupId) {
		return this.jdbc.queryForObject("select status from \"worldCup\" where id = ?", String.class, worldCupId);
	}

	private Instant closedAt(UUID worldCupId) {
		OffsetDateTime closedAt = this.jdbc.queryForObject("select \"closedAt\" from \"worldCup\" where id = ?",
				OffsetDateTime.class, worldCupId);
		return (closedAt != null) ? closedAt.toInstant() : null;
	}

	private String productStatus(UUID productId) {
		return this.jdbc.queryForObject("select status from product where id = ?", String.class, productId);
	}

	private int resultCount(UUID resultId) {
		return this.jdbc.queryForObject("select count(*) from \"worldCupResult\" where id = ?", Integer.class,
				resultId);
	}

	private int worldCupCount(UUID companyId) {
		return this.jdbc.queryForObject("select count(*) from \"worldCup\" where \"companyId\" = ?", Integer.class,
				companyId);
	}

	private static void awaitQuietly(CountDownLatch latch) {
		try {
			latch.await(30, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private record Cup(UUID id, List<UUID> products) {
	}

}
