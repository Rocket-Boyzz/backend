package com.naeilmarket.rocket.imagegeneration.controller;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.imagegeneration.ImageGenerationApiTestBase;
import com.naeilmarket.rocket.imagegeneration.service.ImageInputFingerprint;
import com.naeilmarket.rocket.support.FakeAiServer.RecordedRequest;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-303: 대표 이미지 생성 요청 {@code POST /api/v1/product-image-generations}(ai ADR 2026-11-12 대표 이미지 생성 §3)을 가짜 AI 서버와
 * PostgreSQL 17까지 거쳐 확인한다. 입력 검사 → 그룹 3회 → 입력 그대로 → 하루 상한 → 진행 중 → 보관소 → AI 접수 순서와 각 오류 코드·details,
 * AI 요청 본문, 생성 기록(횟수·지문)을 본다. 작업 완료 처리는 {@link ImageDraftCompletionApiTests}가 맡는다.
 */
class ImageGenerationApiTests extends ImageGenerationApiTestBase {

	/** 하루 상한 검사가 실행한 날과 상관없게 멈추는 시각: 2026-11-12 23:00 KST. */
	private static final Instant NOW = Instant.parse("2026-11-12T14:00:00Z");

	@Autowired
	private AiJobStore aiJobStore;

	@Autowired
	private AiJobProperties aiJobProperties;

	// ===== 접수 =====

	@Test
	@DisplayName("ROC-303: 접수하면 202 { jobId(AI가 준 값), type: image_draft, status, statusUrl, attemptNo: 1, remainingRetries: 2 }을 주고 AI에는 세부 카테고리 이름·중분류 코드를 같은 X-Request-Id로 보낸다")
	void acceptsAndForwardsToAi() throws Exception {
		Fixture f = fixture();
		String aiJobId = aiAccepts("CREATED");
		Map<String, Object> body = body(f);
		body.put("name", "  바삭 그래놀라 ");
		body.put("keyFeatures", " 귀리 70% ");
		body.put("keywords", List.of(" 아침 ", "", "간식"));

		MvcResult result = generate(f.companyId(), body).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.length()").value(6))
			.andExpect(jsonPath("$.jobId").value(aiJobId))
			.andExpect(jsonPath("$.type").value("image_draft"))
			.andExpect(jsonPath("$.status").value("CREATED"))
			.andExpect(jsonPath("$.statusUrl").value("/api/v1/ai-jobs/" + aiJobId))
			.andExpect(jsonPath("$.attemptNo").value(1))
			.andExpect(jsonPath("$.remainingRetries").value(2))
			.andReturn();

		List<RecordedRequest> requests = this.ai.requests();
		assertThat(requests).hasSize(1);
		RecordedRequest sent = requests.get(0);
		assertThat(sent.method()).isEqualTo("POST");
		assertThat(sent.path()).isEqualTo(AI_SUBMIT);
		assertThat(sent.header(RequestIdFilter.HEADER)).isEqualTo(result.getResponse().getHeader(RequestIdFilter.HEADER));
		JsonNode aiBody = JSON.readTree(sent.body());
		assertThat(aiBody.propertyNames()).containsExactly("name", "categoryName", "midCategoryCode", "keyFeatures",
				"keywords");
		assertThat(aiBody.get("name").stringValue()).isEqualTo("바삭 그래놀라");
		assertThat(aiBody.get("categoryName").stringValue()).isEqualTo(f.leafName());
		assertThat(aiBody.get("midCategoryCode").stringValue()).isEqualTo(f.midNaverCode());
		assertThat(aiBody.get("keyFeatures").stringValue()).isEqualTo("귀리 70%");
		assertThat(aiBody.get("keywords").toString()).isEqualTo("[\"아침\",\"간식\"]");
		// 가격·용량·설명은 이미지에 숫자를 넣지 않으려고 보내지 않는다.
		assertThat(sent.body()).doesNotContain("price").doesNotContain("unitLabel").doesNotContain("description");

		Map<String, Object> row = generationRow(aiJobId);
		assertThat(row.get("status")).isEqualTo("requested");
		assertThat(row.get("companyId")).isEqualTo(f.companyId());
		assertThat(row.get("generationGroupId")).isEqualTo(f.groupId());
		assertThat(row.get("inputHash")).isEqualTo(ImageInputFingerprint.hash("바삭 그래놀라", "귀리 70%", f.leaf(),
				List.of("아침", "간식")));
		assertThat(row.get("productImageId")).isNull();
		assertThat(row.get("completedAt")).isNull();
	}

	@Test
	@DisplayName("ROC-303: keywords를 생략하면 AI에는 빈 목록을 보낸다")
	void keywordsAreOptional() throws Exception {
		Fixture f = fixture();
		aiAccepts("CREATED");
		Map<String, Object> body = body(f);
		body.remove("keywords");

		generate(f.companyId(), body).andExpect(status().isAccepted());

		assertThat(JSON.readTree(this.ai.requests().get(0).body()).get("keywords").toString()).isEqualTo("[]");
	}

	@Test
	@DisplayName("ROC-303: 접수 응답이 이미 FAILED여도 202로 그대로 주고 생성 기록은 failed로 남겨 횟수에 넣지 않는다")
	void failedAtAcceptanceReturnsAttempt() throws Exception {
		Fixture f = fixture();
		String aiJobId = aiAccepts("FAILED");

		generate(f.companyId(), body(f)).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("FAILED"));

		assertThat(generationRow(aiJobId).get("status")).isEqualTo("failed");
		aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted()).andExpect(jsonPath("$.attemptNo").value(1));
	}

	// ===== 1. 입력 검사 =====

	@Test
	@DisplayName("ROC-303: 필수값이 빠지면 400 REQUIRED_FIELD_MISSING과 빠진 항목(generationGroupId·name·categoryId·keyFeatures 순서)을 주고 AI를 부르지 않는다")
	void requiredFieldsMissing() throws Exception {
		UUID companyId = insertCompany();

		MvcResult result = this.mvc
			.perform(as(post(GENERATIONS), companyId, AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content("{\"generationGroupId\":null,\"name\":\"  \",\"keyFeatures\":\" \"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("REQUIRED_FIELD_MISSING"))
			.andReturn();

		assertThat(fieldNames(result)).containsExactly("generationGroupId", "name", "categoryId", "keyFeatures");
		assertThat(this.ai.requests()).isEmpty();
		assertThat(generationCount(companyId)).isZero();
	}

	@Test
	@DisplayName("ROC-303: 본문이 없으면 모든 필수값이 빠진 것으로 본다")
	void emptyBody() throws Exception {
		MvcResult result = this.mvc.perform(as(post(GENERATIONS), insertCompany(), AccountRole.COMPANY))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("REQUIRED_FIELD_MISSING"))
			.andReturn();

		assertThat(fieldNames(result)).hasSize(4);
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-303: generationGroupId가 uuid가 아니고 categoryId가 정수가 아니면 400 INVALID_INPUT과 틀린 항목을 모두 준다")
	void invalidFormats() throws Exception {
		MvcResult result = this.mvc
			.perform(as(post(GENERATIONS), insertCompany(), AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content("{\"generationGroupId\":\"not-a-uuid\",\"name\":\"그래놀라\",\"categoryId\":\"1\",\"keyFeatures\":\"귀리\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andReturn();

		assertThat(fieldNames(result)).containsExactly("generationGroupId", "categoryId");
		assertThat(this.ai.requests()).isEmpty();
	}

	@ParameterizedTest(name = "generationGroupId {0}")
	@EnumSource(value = BadGroupId.class)
	@DisplayName("ROC-303: uuid 모양이 아닌 generationGroupId(숫자·중괄호·짧은 형식)는 400 INVALID_INPUT이다")
	void groupIdMustBeCanonicalUuid(BadGroupId bad) throws Exception {
		Fixture f = fixture();
		String body = JSON.writeValueAsString(body(f)).replaceFirst("\"generationGroupId\":\"[^\"]*\"",
				"\"generationGroupId\":" + bad.json);

		MvcResult result = this.mvc
			.perform(as(post(GENERATIONS), f.companyId(), AccountRole.COMPANY).contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andReturn();
		assertThat(fieldNames(result)).containsExactly("generationGroupId");
	}

	@Test
	@DisplayName("ROC-303: 정리한 키워드가 11개면 400 TOO_MANY_KEYWORDS, 빈 값을 빼고 10개면 접수한다")
	void tooManyKeywords() throws Exception {
		Fixture f = fixture();
		Map<String, Object> body = body(f);
		body.put("keywords", keywords(11));
		generate(f.companyId(), body).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("TOO_MANY_KEYWORDS"));
		assertThat(this.ai.requests()).isEmpty();

		List<String> tenWithBlanks = new ArrayList<>(keywords(10));
		tenWithBlanks.add(" ");
		tenWithBlanks.add("");
		body.put("keywords", tenWithBlanks);
		aiAccepts("CREATED");
		generate(f.companyId(), body).andExpect(status().isAccepted());
	}

	@Test
	@DisplayName("ROC-303: 없는 카테고리·세부가 아닌 카테고리는 400 INVALID_INPUT(fields categoryId)이고 AI를 부르지 않는다")
	void unusableCategory() throws Exception {
		Fixture f = fixture();
		int missing = this.jdbc.queryForObject("select coalesce(max(id), 0) + 1000 from category", Integer.class);

		for (int[] categoryAndReason : new int[][] { { missing, 0 }, { f.mid(), 1 }, { f.top(), 1 } }) {
			Map<String, Object> body = body(f);
			body.put("categoryId", categoryAndReason[0]);
			MvcResult result = generate(f.companyId(), body).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
				.andReturn();
			assertThat(fieldNames(result)).containsExactly("categoryId");
			assertThat(fieldReasons(result))
				.containsExactly((categoryAndReason[1] == 0) ? "없는 카테고리입니다." : "세부 카테고리를 선택해 주세요.");
		}
		assertThat(this.ai.requests()).isEmpty();
		assertThat(generationCount(f.companyId())).isZero();
	}

	@Test
	@DisplayName("ROC-303: 입력 검사(400)는 횟수·상한 검사보다 먼저다. 3회를 다 쓴 그룹도 입력이 틀리면 400이다")
	void inputIsValidatedBeforeLimits() throws Exception {
		Fixture f = fixture();
		for (int i = 0; i < 3; i++) {
			insertGeneration(f.companyId(), f.groupId(), "completed", "h" + i, Instant.now().minusSeconds(3600 - i));
		}
		Map<String, Object> body = body(f);
		body.put("name", " ");

		generate(f.companyId(), body).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("REQUIRED_FIELD_MISSING"));
	}

	// ===== 권한 =====

	@ParameterizedTest
	@EnumSource(value = AccountRole.class, names = { "CONSUMER", "OPERATOR" })
	@DisplayName("ROC-303: 소비자·운영자는 403 FORBIDDEN이고 AI를 부르지 않는다")
	void nonCompanyForbidden(AccountRole role) throws Exception {
		Fixture f = fixture();

		this.mvc
			.perform(as(post(GENERATIONS), UUID.randomUUID(), role).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(body(f))))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
		assertThat(this.ai.requests()).isEmpty();
	}

	@Test
	@DisplayName("ROC-303: 비회원은 401 UNAUTHORIZED다")
	void anonymousUnauthorized() throws Exception {
		Fixture f = fixture();

		this.mvc
			.perform(post(GENERATIONS).contentType(MediaType.APPLICATION_JSON)
				.content(JSON.writeValueAsString(body(f))))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
		assertThat(this.ai.requests()).isEmpty();
	}

	// ===== 2. 그룹 3회 =====

	@Test
	@DisplayName("ROC-303: 처음 1회 + 재시도 2회까지 허용하고, 입력을 바꿔도 4번째는 409 IMAGE_GENERATION_LIMIT { maxAttempts: 3 }이다")
	void groupAllowsThreeAttempts() throws Exception {
		Fixture f = fixture();
		int[] expectedRemaining = { 2, 1, 0 };
		for (int attempt = 1; attempt <= 3; attempt++) {
			String aiJobId = aiAccepts("CREATED");
			Map<String, Object> body = body(f);
			body.put("keyFeatures", "귀리 " + attempt + "0%");
			generate(f.companyId(), body).andExpect(status().isAccepted())
				.andExpect(jsonPath("$.attemptNo").value(attempt))
				.andExpect(jsonPath("$.remainingRetries").value(expectedRemaining[attempt - 1]));
			completeInDb(aiJobId);
		}
		this.ai.reset();
		Map<String, Object> fourth = body(f);
		fourth.put("keyFeatures", "완전히 다른 특징");

		generate(f.companyId(), fourth).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error.code").value("IMAGE_GENERATION_LIMIT"))
			.andExpect(jsonPath("$.error.details.maxAttempts").value(3))
			.andExpect(jsonPath("$.error.details.length()").value(1));
		assertThat(this.ai.requests()).isEmpty();
		assertThat(generationCount(f.companyId())).isEqualTo(3);
	}

	@Test
	@DisplayName("ROC-303: failed 시도는 횟수에 넣지 않는다. 완료 2번 + 실패 2번이어도 3번째 시도(attemptNo 3)를 할 수 있다")
	void failedAttemptsAreGivenBack() throws Exception {
		Fixture f = fixture();
		Instant base = Instant.now().minusSeconds(7200);
		insertGeneration(f.companyId(), f.groupId(), "completed", "h1", base);
		insertGeneration(f.companyId(), f.groupId(), "failed", "h2", base.plusSeconds(10));
		insertGeneration(f.companyId(), f.groupId(), "failed", "h3", base.plusSeconds(20));
		insertGeneration(f.companyId(), f.groupId(), "completed", "h4", base.plusSeconds(30));
		aiAccepts("CREATED");

		generate(f.companyId(), body(f)).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.attemptNo").value(3))
			.andExpect(jsonPath("$.remainingRetries").value(0));
	}

	@Test
	@DisplayName("ROC-303: 횟수는 기업과 그룹이 모두 같은 기록만 센다. 다른 기업이 같은 그룹 uuid를 써도 서로의 횟수에 영향이 없다")
	void groupsAreScopedToCompany() throws Exception {
		Fixture f = fixture();
		for (int i = 0; i < 3; i++) {
			insertGeneration(f.companyId(), f.groupId(), "completed", "h" + i, Instant.now().minusSeconds(3600 - i));
		}
		UUID otherCompany = insertCompany();
		aiAccepts("CREATED");

		generate(otherCompany, body(f)).andExpect(status().isAccepted()).andExpect(jsonPath("$.attemptNo").value(1));
		generate(f.companyId(), body(f)).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error.code").value("IMAGE_GENERATION_LIMIT"));
	}

	// ===== 3. 입력 그대로 =====

	@Test
	@DisplayName("ROC-303: 마지막 완료된 시도와 입력이 같으면 409 IMAGE_INPUT_UNCHANGED다. 공백·키워드 순서·빈 키워드만 달라도 같은 입력이다")
	void unchangedInputIsRejected() throws Exception {
		Fixture f = fixture();
		String aiJobId = aiAccepts("CREATED");
		Map<String, Object> first = body(f);
		first.put("keywords", List.of("아침", "간식"));
		generate(f.companyId(), first).andExpect(status().isAccepted());
		completeInDb(aiJobId);
		this.ai.reset();

		Map<String, Object> same = body(f);
		same.put("name", "  바삭   그래놀라 ");
		same.put("keyFeatures", " 귀리 70% ");
		same.put("keywords", List.of("간식", "", " 아침 "));
		generate(f.companyId(), same).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error.code").value("IMAGE_INPUT_UNCHANGED"));
		assertThat(this.ai.requests()).isEmpty();
		assertThat(generationCount(f.companyId())).isEqualTo(1);

		Map<String, Object> changed = body(f);
		changed.put("keywords", List.of("아침", "간식", "견과"));
		aiAccepts("CREATED");
		generate(f.companyId(), changed).andExpect(status().isAccepted()).andExpect(jsonPath("$.attemptNo").value(2));
	}

	@Test
	@DisplayName("ROC-303: 비교하는 것은 마지막 완료된 시도뿐이다. 실패한 시도와는 비교하지 않아 같은 입력으로 다시 시도할 수 있다")
	void failedAttemptDoesNotBlockSameInput() throws Exception {
		Fixture f = fixture();
		String hash = ImageInputFingerprint.hash("바삭 그래놀라", "귀리 70%", f.leaf(), List.of());
		insertGeneration(f.companyId(), f.groupId(), "failed", hash, Instant.now().minusSeconds(600));
		aiAccepts("CREATED");

		generate(f.companyId(), body(f)).andExpect(status().isAccepted()).andExpect(jsonPath("$.attemptNo").value(1));
	}

	@Test
	@DisplayName("ROC-303: 검사 순서에서 3회 소진(IMAGE_GENERATION_LIMIT)이 입력 그대로(IMAGE_INPUT_UNCHANGED)보다 먼저다")
	void limitComesBeforeUnchanged() throws Exception {
		Fixture f = fixture();
		String hash = ImageInputFingerprint.hash("바삭 그래놀라", "귀리 70%", f.leaf(), List.of());
		Instant base = Instant.now().minusSeconds(3600);
		insertGeneration(f.companyId(), f.groupId(), "completed", "h1", base);
		insertGeneration(f.companyId(), f.groupId(), "completed", "h2", base.plusSeconds(10));
		insertGeneration(f.companyId(), f.groupId(), "completed", hash, base.plusSeconds(20));

		generate(f.companyId(), body(f)).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error.code").value("IMAGE_GENERATION_LIMIT"));
	}

	// ===== 4. 기업 하루 상한 =====

	@Test
	@DisplayName("ROC-303: 기업이 오늘(KST) 20회를 요청했으면 429 IMAGE_GENERATION_DAILY_LIMIT { limit: 20 }이다. 새 그룹을 만들어도, 요청 중·완료·실패가 섞여 있어도 같다")
	void dailyLimitReached() throws Exception {
		this.clock.fixAt(NOW);
		Fixture f = fixture();
		String[] statuses = { "completed", "requested", "failed" };
		for (int i = 0; i < 20; i++) {
			insertGeneration(f.companyId(), UUID.randomUUID(), statuses[i % 3], "h" + i, NOW.minusSeconds(60L + i));
		}

		generate(f.companyId(), body(f)).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.error.code").value("IMAGE_GENERATION_DAILY_LIMIT"))
			.andExpect(jsonPath("$.error.details.limit").value(20))
			.andExpect(jsonPath("$.error.details.length()").value(1));
		assertThat(this.ai.requests()).isEmpty();
		assertThat(generationCount(f.companyId())).isEqualTo(20);
	}

	@Test
	@DisplayName("ROC-303: 하루 상한은 끊겼든 아니든 요청한 횟수를 모두 센다(사용자 결정 2026-11-12). failed와 10분 지난 requested(결과를 조회하지 않은 요청)도 센다")
	void dailyLimitCountsFailedAndStaleRequestedToo() throws Exception {
		this.clock.fixAt(NOW);
		Fixture f = fixture();
		for (int i = 0; i < 10; i++) {
			insertGeneration(f.companyId(), UUID.randomUUID(), "failed", "f" + i, NOW.minusSeconds(100L + i));
		}
		for (int i = 0; i < 5; i++) {
			insertGeneration(f.companyId(), UUID.randomUUID(), "requested", "s" + i,
					NOW.minus(Duration.ofMinutes(30)).minusSeconds(i));
		}
		for (int i = 0; i < 5; i++) {
			insertGeneration(f.companyId(), UUID.randomUUID(), "completed", "c" + i, NOW.minusSeconds(200L + i));
		}

		generate(f.companyId(), body(f)).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.error.code").value("IMAGE_GENERATION_DAILY_LIMIT"));

		assertThat(this.ai.requests()).isEmpty();
		assertThat(generationCount(f.companyId())).isEqualTo(20);
	}

	@Test
	@DisplayName("ROC-303: 19회까지는 접수한다. 하루 상한은 오늘(KST) 그 기업의 기록 전체를 세고 다른 기업·어제 기록은 세지 않는다")
	void dailyLimitCountsTodaysRecordsOfTheCompany() throws Exception {
		this.clock.fixAt(NOW);
		Fixture f = fixture();
		UUID otherCompany = insertCompany();
		// 오늘(11-12 KST) 시작 = 11-11T15:00:00Z. 어제의 마지막 순간은 세지 않고 오늘의 첫 순간은 센다.
		Instant todayStart = Instant.parse("2026-11-11T15:00:00Z");
		insertGeneration(f.companyId(), UUID.randomUUID(), "completed", "y1", todayStart.minusSeconds(1));
		insertGeneration(f.companyId(), UUID.randomUUID(), "failed", "y2", todayStart.minus(Duration.ofHours(5)));
		insertGeneration(f.companyId(), UUID.randomUUID(), "failed", "f1", NOW.minusSeconds(100));
		insertGeneration(f.companyId(), UUID.randomUUID(), "failed", "f2", NOW.minusSeconds(101));
		for (int i = 0; i < 25; i++) {
			insertGeneration(otherCompany, UUID.randomUUID(), "completed", "o" + i, NOW.minusSeconds(200L + i));
		}
		insertGeneration(f.companyId(), UUID.randomUUID(), "completed", "first-of-day", todayStart);
		for (int i = 1; i <= 16; i++) {
			insertGeneration(f.companyId(), UUID.randomUUID(), "completed", "t" + i, NOW.minusSeconds(300L + i));
		}
		// 오늘 센 기록 19개(첫 순간 1 + 완료 16 + 실패 2), 어제 2·다른 기업 25는 제외
		aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted());

		// 이제 오늘 20개다.
		aiAccepts("CREATED");
		Map<String, Object> other = body(f);
		other.put("generationGroupId", UUID.randomUUID().toString());
		generate(f.companyId(), other).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.error.code").value("IMAGE_GENERATION_DAILY_LIMIT"));
	}

	@Test
	@DisplayName("ROC-303: KST 자정이 지나면 하루 상한이 다시 0부터 센다")
	void dailyLimitResetsAtKstMidnight() throws Exception {
		Instant beforeMidnight = Instant.parse("2026-11-12T14:59:59Z");
		this.clock.fixAt(beforeMidnight);
		Fixture f = fixture();
		for (int i = 0; i < 20; i++) {
			insertGeneration(f.companyId(), UUID.randomUUID(), "completed", "h" + i, beforeMidnight.minusSeconds(60L + i));
		}
		generate(f.companyId(), body(f)).andExpect(status().isTooManyRequests());

		this.clock.fixAt(Instant.parse("2026-11-12T15:00:00Z"));
		aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted());
	}

	@Test
	@DisplayName("ROC-303: 검사 순서에서 입력 그대로(IMAGE_INPUT_UNCHANGED)가 하루 상한보다 먼저, 하루 상한이 진행 중보다 먼저다")
	void checkOrderAcrossLimits() throws Exception {
		this.clock.fixAt(NOW);
		Fixture f = fixture();
		String hash = ImageInputFingerprint.hash("바삭 그래놀라", "귀리 70%", f.leaf(), List.of());
		for (int i = 0; i < 19; i++) {
			insertGeneration(f.companyId(), UUID.randomUUID(), "completed", "h" + i, NOW.minusSeconds(3600L + i));
		}
		insertGeneration(f.companyId(), f.groupId(), "completed", hash, NOW.minusSeconds(1000));
		insertGeneration(f.companyId(), f.groupId(), "requested", "h-running", NOW.minusSeconds(30));

		// 같은 입력 + 하루 상한(20) + 진행 중 → 입력 그대로
		generate(f.companyId(), body(f)).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error.code").value("IMAGE_INPUT_UNCHANGED"));

		// 입력을 바꾸면 하루 상한 + 진행 중 → 하루 상한
		Map<String, Object> changed = body(f);
		changed.put("keyFeatures", "바뀐 특징");
		generate(f.companyId(), changed).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.error.code").value("IMAGE_GENERATION_DAILY_LIMIT"));
	}

	// ===== 5. 진행 중 =====

	@Test
	@DisplayName("ROC-303: 같은 그룹에 10분 안의 requested가 있으면 409 IMAGE_GENERATION_IN_PROGRESS다(두 번 눌러 횟수를 두 번 쓰지 않는다)")
	void inProgressIsRejected() throws Exception {
		this.clock.fixAt(NOW);
		Fixture f = fixture();
		String aiJobId = aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted());
		this.ai.reset();
		Map<String, Object> changed = body(f);
		changed.put("keyFeatures", "바뀐 특징");

		this.clock.fixAt(NOW.plus(Duration.ofMinutes(9)).plusSeconds(59));
		generate(f.companyId(), changed).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error.code").value("IMAGE_GENERATION_IN_PROGRESS"));
		assertThat(this.ai.requests()).isEmpty();
		assertThat(generationCount(f.companyId())).isEqualTo(1);
		assertThat(generationRow(aiJobId).get("status")).isEqualTo("requested");
	}

	@Test
	@DisplayName("ROC-303: requested로 10분이 지난 기록은 실패로 보아 진행 중에서 빼고, 이 요청을 처리할 때 failed로 바꾼다. 횟수에도 넣지 않는다")
	void staleRequestedIsFailedWhenProcessing() throws Exception {
		this.clock.fixAt(NOW);
		Fixture f = fixture();
		String oldJob = aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted());

		this.clock.fixAt(NOW.plus(Duration.ofMinutes(10)));
		String newJob = aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.jobId").value(newJob))
			.andExpect(jsonPath("$.attemptNo").value(1))
			.andExpect(jsonPath("$.remainingRetries").value(2));

		assertThat(generationRow(oldJob).get("status")).isEqualTo("failed");
		assertThat(generationRow(newJob).get("status")).isEqualTo("requested");
	}

	@Test
	@DisplayName("ROC-303: 진행 중 기록은 다른 그룹에는 영향이 없다(같은 기업의 다른 그룹은 접수한다)")
	void inProgressIsPerGroup() throws Exception {
		Fixture f = fixture();
		insertGeneration(f.companyId(), UUID.randomUUID(), "requested", "h", Instant.now().minusSeconds(30));
		aiAccepts("CREATED");

		generate(f.companyId(), body(f)).andExpect(status().isAccepted());
	}

	// ===== 6. 보관소·AI 접수 오류 =====

	@Test
	@DisplayName("ROC-303: AI 작업 보관소가 진행 중 작업만으로 꽉 차면 AI를 부르지 않고 503 AI_UNAVAILABLE이며 생성 기록도 남기지 않는다")
	void fullStoreRejectsBeforeCallingAi() throws Exception {
		Fixture f = fixture();
		Instant filledAt = Instant.now().plus(Duration.ofDays(365));
		this.clock.fixAt(filledAt);
		try {
			int maxEntries = this.aiJobProperties.maxEntries();
			int filled = 0;
			while (this.aiJobStore.hasRoom() && filled <= maxEntries) {
				this.aiJobStore.add("filler-" + UUID.randomUUID(), "image_draft", f.companyId(), "filler-" + filled,
						AiJobStatus.CREATED);
				filled++;
			}
			assertThat(this.aiJobStore.hasRoom()).isFalse();
			aiAccepts("CREATED");

			generate(f.companyId(), body(f)).andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"))
				.andExpect(jsonPath("$.error.message").value(AiJobStore.CAPACITY_MESSAGE));
			assertThat(this.ai.requests()).isEmpty();
			assertThat(generationCount(f.companyId())).isZero();
		}
		finally {
			this.clock.fixAt(filledAt.plus(this.aiJobProperties.ttl()));
			this.aiJobStore.size();
			this.clock.reset();
		}
	}

	@Test
	@DisplayName("ROC-303: AI 접수 오류(503 AI_BUDGET_EXCEEDED·AI_UNAVAILABLE)는 같은 상태·code로 전달하고 생성 기록을 남기지 않아 횟수를 쓰지 않는다")
	void forwardsAiErrorsWithoutRecording() throws Exception {
		Fixture f = fixture();

		this.ai.respond("POST", AI_SUBMIT, 503,
				"{\"error\":{\"code\":\"AI_BUDGET_EXCEEDED\",\"message\":\"이번 달 AI 예산을 모두 썼습니다.\",\"details\":{}}}");
		generate(f.companyId(), body(f)).andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_BUDGET_EXCEEDED"));

		this.ai.respond("POST", AI_SUBMIT, 503, "{\"error\":{\"code\":\"AI_UNAVAILABLE\",\"message\":\"생성 오류\","
				+ "\"details\":{\"traceId\":\"run-9\"}}}");
		generate(f.companyId(), body(f)).andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"))
			.andExpect(jsonPath("$.error.details.traceId").value("run-9"));

		this.ai.respond("POST", AI_SUBMIT, 400, "{\"error\":{\"code\":\"REQUIRED_FIELD_MISSING\",\"message\":\"x\","
				+ "\"details\":{\"fields\":[\"midCategoryCode\"]}}}");
		generate(f.companyId(), body(f)).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("REQUIRED_FIELD_MISSING"));

		assertThat(generationCount(f.companyId())).isZero();
		aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted()).andExpect(jsonPath("$.attemptNo").value(1));
	}

	@Test
	@DisplayName("ROC-303: AI jobId가 경로에 쓸 수 없는 모양이거나 이미 보관 중인 ID면 보관하지 않고 503 AI_UNAVAILABLE이며 기록을 남기지 않는다")
	void unusableOrDuplicateAiJobId() throws Exception {
		Fixture f = fixture();
		this.ai.respond("POST", AI_SUBMIT, 202, "{\"jobId\":\"a/b\",\"type\":\"image_draft\",\"status\":\"CREATED\"}");
		generate(f.companyId(), body(f)).andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"));

		String dup = aiAccepts("CREATED", "ai-image-dup-" + UUID.randomUUID());
		generate(f.companyId(), body(f)).andExpect(status().isAccepted());
		Map<String, Object> changed = body(f);
		changed.put("generationGroupId", UUID.randomUUID().toString());
		generate(f.companyId(), changed).andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"));

		assertThat(generationCount(f.companyId())).isEqualTo(1);
		assertThat(generationRow(dup).get("status")).isEqualTo("requested");
	}

	static List<String> keywords(int count) {
		List<String> keywords = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			keywords.add("키워드" + i);
		}
		return keywords;
	}

	/** 형식이 uuid가 아닌 {@code generationGroupId} 값(JSON 조각). */
	enum BadGroupId {

		NUMBER("12345"), BRACED("\"{0f8fad5b-d9cb-469f-a165-70867728950e}\""), SHORT("\"1-1-1-1-1\""),
		NO_HYPHENS("\"0f8fad5bd9cb469fa16570867728950e\"");

		private final String json;

		BadGroupId(String json) {
			this.json = json;
		}

	}

}
