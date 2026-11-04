package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.naeilmarket.rocket.ai.client.AiJob;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiProperties;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.service.AiJobFailure;
import com.naeilmarket.rocket.ai.job.store.AiJobProperties;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.ideaanalysis.service.IdeaAnalysisRecords.NaverStage;
import com.naeilmarket.rocket.naver.NaverDatalabClient;
import com.naeilmarket.rocket.naver.NaverPeriod;
import com.naeilmarket.rocket.naver.NaverProperties;
import com.naeilmarket.rocket.naver.NaverResult;
import com.naeilmarket.rocket.naver.NaverSearchAdClient;
import com.naeilmarket.rocket.naver.TrendPoint;
import com.naeilmarket.rocket.support.FakeAiServer;
import com.naeilmarket.rocket.support.FakeNaverServer;
import com.naeilmarket.rocket.support.MutableClock;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-195: 1차 분석 네이버 단계의 제출 분기와 반복 제한. 가짜 AI·네이버 서버(실제 소켓)와 멈춘 시계로, 조회(afterStore)를 직접 불러 확인한다.
 * <ul>
 * <li>409 JOB_EXPIRED·404 → SUBMITTED(WARN), 400 → 최소 본문 한 번 → 다시 400이면 GAVE_UP(알림 한 번)</li>
 * <li>503 → 4·8·16·32초 간격, 다음 시도 시각 전의 조회는 아무것도 안 함, 5번째 실패에서 GAVE_UP. 네이버는 처음 한 번만 부름</li>
 * <li>스레드풀 거절 → NOT_STARTED, 쓸 요소 없음 → GAVE_UP, 수집 예외 → 최소 본문, Error로 끝나도 IN_PROGRESS가 남지 않음</li>
 * <li>기록은 접수 때만 만들고 조회 때 되살리지 않음, 동시 완료로 기록이 없으면 결과를 바꾸지 않음</li>
 * </ul>
 */
@ExtendWith(OutputCaptureExtension.class)
class IdeaAnalysisProgressHandlerTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Instant NOW = Instant.parse("2026-11-04T03:00:00Z");

	private static final String REQUEST_ID = "req_0123456789ab";

	private static final String KEYWORDS = "/v1/datalab/shopping/category/keywords";

	private final MutableClock clock = new MutableClock();

	private final List<AiJobFailure> alerts = new CopyOnWriteArrayList<>();

	private FakeAiServer ai;

	private FakeNaverServer naver;

	private AiJobStore store;

	private IdeaAnalysisRecords records;

	private IdeaAnalysisProgressHandler handler;

	@BeforeEach
	void setUp() {
		this.clock.fixAt(NOW);
		this.ai = FakeAiServer.start();
		this.naver = FakeNaverServer.start();
		this.naver.respond("POST", KEYWORDS, 200, "{\"results\":[{\"title\":\"트러플\",\"data\":[{\"period\":\"2026-09-07\",\"ratio\":1}]}]}");
		this.naver.respond("POST", "/v1/datalab/shopping/category/keyword/gender", 200, "{\"results\":[]}");
		this.naver.respond("POST", "/v1/datalab/shopping/category/keyword/age", 200, "{\"results\":[]}");
		this.naver.respond("GET", "/keywordstool", 200, "{\"keywordList\":[]}");
		AiJobProperties jobProperties = new AiJobProperties(Duration.ofHours(24), 100);
		this.store = new AiJobStore(jobProperties, this.clock);
		this.records = new IdeaAnalysisRecords(this.store, jobProperties, this.clock);
		this.handler = handler(naverDatalab(), new IdeaAnalysisProperties(1, 1));
	}

	@AfterEach
	void tearDown() {
		this.handler.shutdown();
		this.ai.stop();
		this.naver.stop();
	}

	@Test
	@DisplayName("ROC-195: 409 JOB_EXPIRED와 404 JOB_NOT_FOUND는 다시 보내도 소용없으므로 SUBMITTED로 두고 WARN을 남긴다")
	void expiredOrNotFoundCountsAsSubmitted(CapturedOutput output) throws Exception {
		StoredAiJob expired = newJob();
		this.ai.respond("POST", naverResultsPath(expired), 409,
				"{\"error\":{\"code\":\"JOB_EXPIRED\",\"message\":\"x\",\"details\":{}}}");
		StoredAiJob gone = newJob();
		this.ai.respond("POST", naverResultsPath(gone), 404,
				"{\"error\":{\"code\":\"JOB_NOT_FOUND\",\"message\":\"x\",\"details\":{}}}");

		poll(expired);
		poll(gone);

		assertThat(this.records.stage(expired.jobId())).contains(NaverStage.SUBMITTED);
		assertThat(this.records.stage(gone.jobId())).contains(NaverStage.SUBMITTED);
		assertThat(output.getAll()).contains("AI no longer waits for naver results: jobId=" + expired.jobId())
			.contains("AI no longer waits for naver results: jobId=" + gone.jobId());
		assertThat(this.alerts).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: 400이면 같은 본문을 다시 보내지 않고 최소 본문을 한 번 보내고, 그것도 400이면 GAVE_UP(ERROR·알림 한 번)이다")
	void badRequestSendsMinimalOnceThenGivesUp(CapturedOutput output) throws Exception {
		StoredAiJob job = newJob();
		this.ai.respond("POST", naverResultsPath(job), 400,
				"{\"error\":{\"code\":\"INVALID_INPUT\",\"message\":\"x\",\"details\":{}}}");

		poll(job);

		List<FakeAiServer.RecordedRequest> sent = this.ai.requests("POST", naverResultsPath(job));
		assertThat(sent).hasSize(2);
		JsonNode minimal = JSON.readTree(sent.get(1).body());
		assertThat(minimal.get("groups")).hasSize(1);
		assertThat(minimal.get("groups").get(0).get("items")).allSatisfy((item) -> {
			assertThat(item.get("status").stringValue()).isEqualTo("failed");
			assertThat(item.get("errorCode").stringValue()).isEqualTo("HTTP_ERROR");
		});
		assertThat(minimal.get("searchVolume").isEmpty()).isTrue();
		assertThat(this.records.stage(job.jobId())).contains(NaverStage.GAVE_UP);
		assertThat(this.alerts).singleElement().satisfies((alert) -> {
			assertThat(alert.code()).isEqualTo(IdeaAnalysisProgressHandler.GAVE_UP_CODE);
			assertThat(alert.type()).isEqualTo("idea_analysis");
			assertThat(alert.traceId()).isEqualTo("trace-1");
		});
		assertThat(count(output.getAll(), "AI rejected naver results (backend request bug)")).isEqualTo(1);
		assertThat(count(output.getAll(), "idea analysis naver stage gave up")).isEqualTo(1);

		// 그만둔 작업은 다시 조회돼도 아무것도 하지 않는다.
		this.clock.fixAt(NOW.plus(Duration.ofMinutes(10)));
		poll(job);
		assertThat(this.ai.requests("POST", naverResultsPath(job))).hasSize(2);
		assertThat(this.alerts).hasSize(1);
	}

	@Test
	@DisplayName("ROC-195: 400 뒤 최소 본문이 202면 SUBMITTED이고 알림은 없다")
	void badRequestThenMinimalAccepted() throws Exception {
		StoredAiJob job = newJob();
		this.ai.respond("POST", naverResultsPath(job), 400,
				"{\"error\":{\"code\":\"INVALID_INPUT\",\"message\":\"x\",\"details\":{}}}");
		this.ai.respondWhenBodyContains("POST", naverResultsPath(job), "\"searchVolume\":[]", 202,
				"{\"jobId\":\"" + job.jobId() + "\",\"type\":\"idea_analysis\",\"status\":\"RUNNING\"}", 0);
		// 정상 본문에는 검색 수가 있어 위 조건에 걸리지 않는다.
		this.naver.respond("GET", "/keywordstool", 200,
				"{\"keywordList\":[{\"relKeyword\":\"트러플\",\"monthlyPcQcCnt\":1,\"monthlyMobileQcCnt\":2}]}");

		poll(job);

		assertThat(this.ai.requests("POST", naverResultsPath(job))).hasSize(2);
		assertThat(this.records.stage(job.jobId())).contains(NaverStage.SUBMITTED);
		assertThat(this.alerts).isEmpty();
	}

	@Test
	@DisplayName("ROC-195: AI 연결 실패(503)는 4·8·16·32초 간격으로 다시 보내고, 시각 전의 조회는 아무것도 하지 않으며, 5번째 실패에서 GAVE_UP이다. 네이버는 한 번만 부른다")
	void unavailableRetriesWithBackoffThenGivesUp(CapturedOutput output) throws Exception {
		StoredAiJob job = newJob();
		this.ai.dropConnection("POST", naverResultsPath(job));

		poll(job);
		int naverCalls = this.naver.requests().size();
		assertThat(this.ai.requests("POST", naverResultsPath(job))).hasSize(1);

		Instant at = NOW;
		long[] delays = { 4, 8, 16, 32 };
		for (int i = 0; i < delays.length; i++) {
			this.clock.fixAt(at.plusSeconds(delays[i]).minusMillis(1));
			poll(job);
			assertThat(this.ai.requests("POST", naverResultsPath(job))).as("before retry %d", i + 1).hasSize(i + 1);
			at = at.plusSeconds(delays[i]);
			this.clock.fixAt(at);
			poll(job);
			assertThat(this.ai.requests("POST", naverResultsPath(job))).as("retry %d", i + 1).hasSize(i + 2);
		}

		assertThat(this.records.stage(job.jobId())).contains(NaverStage.GAVE_UP);
		assertThat(this.naver.requests()).hasSize(naverCalls);
		assertThat(this.alerts).singleElement().satisfies((alert) -> assertThat(alert.attempts()).isEqualTo(5));
		// 반복 로그는 처음만 WARN이다(나머지는 DEBUG라 기본 로그 수준에서는 보이지 않는다).
		assertThat(count(output.getAll(), "could not submit naver results; will retry")).isEqualTo(1);
		this.clock.fixAt(at.plus(Duration.ofHours(1)));
		poll(job);
		assertThat(this.ai.requests("POST", naverResultsPath(job))).hasSize(5);
	}

	@Test
	@DisplayName("ROC-195: 재시도 간격은 4초부터 두 배씩, 60초를 넘지 않는다")
	void retryDelay() {
		assertThat(List.of(1, 2, 3, 4, 5, 6, 30).stream().map(IdeaAnalysisProgressHandler::retryDelay).toList())
			.containsExactly(Duration.ofSeconds(4), Duration.ofSeconds(8), Duration.ofSeconds(16), Duration.ofSeconds(32),
					Duration.ofSeconds(60), Duration.ofSeconds(60), Duration.ofSeconds(60));
	}

	@Test
	@DisplayName("ROC-195: 스레드풀(1개·대기 1개)이 가득 차 거절되면 NOT_STARTED로 되돌리고 다음 조회 때 다시 한다")
	void rejectedByPoolIsReleased(CapturedOutput output) throws Exception {
		this.naver.respondAfter("POST", KEYWORDS, 200, "{\"results\":[]}", 700);
		StoredAiJob first = newJob();
		StoredAiJob second = newJob();
		StoredAiJob third = newJob();
		for (StoredAiJob job : List.of(first, second, third)) {
			accept(job);
		}

		this.handler.afterStore(first, waiting(first), REQUEST_ID);
		this.handler.afterStore(second, waiting(second), REQUEST_ID);
		this.handler.afterStore(third, waiting(third), REQUEST_ID);

		assertThat(this.records.stage(third.jobId())).contains(NaverStage.NOT_STARTED);
		assertThat(output.getAll()).contains("naver stage rejected (worker queue full)");
		awaitIdle();
		poll(third);
		assertThat(this.records.stage(third.jobId())).contains(NaverStage.SUBMITTED);
	}

	@Test
	@DisplayName("ROC-195: 1차 결과에 쓸 요소가 없으면 반복하지 않고 바로 GAVE_UP(네이버·AI 호출 없음)이다")
	void unusablePhaseOneGivesUp() throws Exception {
		StoredAiJob job = newJob();

		this.handler.afterStore(job, new AiJob(job.jobId(), "idea_analysis", AiJobStatus.WAITING, "trace-1", null,
				JSON.readTree("{\"elements\":[]}"), null), REQUEST_ID);
		awaitIdle();

		assertThat(this.records.stage(job.jobId())).contains(NaverStage.GAVE_UP);
		assertThat(this.naver.requests()).isEmpty();
		assertThat(this.ai.requests()).isEmpty();
		assertThat(this.alerts).hasSize(1);
	}

	@Test
	@DisplayName("ROC-195: 단계 격리 밖의 예상하지 못한 수집 오류는 다시 수집하지 않고 최소 본문을 보낸다")
	void unexpectedCollectionErrorSendsMinimal() throws Exception {
		NaverResultsCollector broken = new NaverResultsCollector(naverDatalab(),
				new NaverSearchAdClient(naverProperties(), this.clock), naverProperties(), this.clock) {

			@Override
			NaverResults collect(JsonNode phaseOne, String requestId) {
				throw new IllegalStateException("bug");
			}

		};
		this.handler.shutdown();
		this.handler = new IdeaAnalysisProgressHandler(this.records, broken, aiClient(), null, JSON, this.alerts::add,
				this.clock, new IdeaAnalysisProperties(1, 1));
		StoredAiJob job = newJob();

		poll(job);

		List<FakeAiServer.RecordedRequest> sent = this.ai.requests("POST", naverResultsPath(job));
		assertThat(sent).hasSize(1);
		assertThat(JSON.readTree(sent.get(0).body()).get("searchVolume").isEmpty()).isTrue();
		assertThat(this.records.stage(job.jobId())).contains(NaverStage.SUBMITTED);
	}

	@Test
	@DisplayName("ROC-195: 수집한 본문은 남겨 두고, 제출 실패 뒤 다시 보낼 때 네이버(실패한 단계 포함)를 다시 부르지 않는다")
	void collectedBodyIsReused() throws Exception {
		AtomicInteger calls = new AtomicInteger();
		NaverDatalabClient throwing = new NaverDatalabClient(naverProperties()) {

			@Override
			public NaverResult<Map<String, List<TrendPoint>>> keywordTrends(String categoryCode, List<String> keywords,
					NaverPeriod period, String requestId) {
				calls.incrementAndGet();
				throw new IllegalStateException("elements broke");
			}

		};
		this.handler.shutdown();
		this.handler = handler(throwing, new IdeaAnalysisProperties(1, 1));
		StoredAiJob job = newJob();
		this.ai.dropConnection("POST", naverResultsPath(job));

		poll(job);
		int afterFirst = calls.get();
		this.ai.respond("POST", naverResultsPath(job), 202,
				"{\"jobId\":\"" + job.jobId() + "\",\"type\":\"idea_analysis\",\"status\":\"RUNNING\"}");
		this.clock.fixAt(NOW.plusSeconds(4));
		poll(job);

		List<FakeAiServer.RecordedRequest> sent = this.ai.requests("POST", naverResultsPath(job));
		assertThat(sent).hasSize(2);
		assertThat(sent.get(1).body()).isEqualTo(sent.get(0).body());
		assertThat(JSON.readTree(sent.get(1).body()).get("groups").get(0).get("items").get(0).get("errorCode")
			.stringValue()).isEqualTo("HTTP_ERROR");
		assertThat(calls.get()).isEqualTo(afterFirst);
		assertThat(this.records.stage(job.jobId())).contains(NaverStage.SUBMITTED);
	}

	@Test
	@DisplayName("ROC-195: Error로 끝나도 IN_PROGRESS가 남지 않고 간격을 두어 다시 할 수 있다")
	void errorDoesNotLeaveInProgress() throws Exception {
		NaverResultsCollector erroring = new NaverResultsCollector(naverDatalab(),
				new NaverSearchAdClient(naverProperties(), this.clock), naverProperties(), this.clock) {

			@Override
			NaverResults collect(JsonNode phaseOne, String requestId) {
				throw new AssertionError("simulated Error");
			}

		};
		this.handler.shutdown();
		this.handler = new IdeaAnalysisProgressHandler(this.records, erroring, aiClient(), null, JSON, this.alerts::add,
				this.clock, new IdeaAnalysisProperties(1, 1));
		StoredAiJob job = newJob();

		poll(job);

		assertThat(this.records.stage(job.jobId())).contains(NaverStage.NOT_STARTED);
		assertThat(this.records.find(job.jobId()).orElseThrow().failedAttempts()).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-195: 기록은 접수 때만 만든다. 기록이 없는 WAITING 조회는 단계를 시작하지 않고 WARN을 한 번만 남긴다")
	void missingRecordIsNotRecreated(CapturedOutput output) throws Exception {
		StoredAiJob job = this.store.add("ai-idea-" + UUID.randomUUID(), "idea_analysis", UUID.randomUUID(),
				"k-" + UUID.randomUUID(), AiJobStatus.WAITING).orElseThrow();

		this.handler.afterStore(job, waiting(job), REQUEST_ID);
		this.handler.afterStore(job, waiting(job), REQUEST_ID);
		awaitIdle();

		assertThat(this.records.stage(job.jobId())).isEmpty();
		assertThat(this.naver.requests()).isEmpty();
		assertThat(count(output.getAll(), "is WAITING but has no record")).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-195: 완료 결과를 볼 때 기록이 이미 없으면(동시 조회가 먼저 끝냄) 결과를 바꾸지 않고 DB를 부르지 않는다. 작업이 지워지면 기록도 지운다")
	void completedWithoutRecordAndRemoval() throws Exception {
		StoredAiJob job = newJob();
		AiJob completed = new AiJob(job.jobId(), "idea_analysis", AiJobStatus.COMPLETED, "t", null,
				JSON.readTree("{\"elements\":[]}"), null);

		this.handler.onRemoved(job.jobId());

		assertThat(this.records.stage(job.jobId())).isEmpty();
		// 가격 통계 서비스가 null이라 불렀다면 예외로 null이 붙었을 것이다.
		assertThat(this.handler.beforeStore(job, completed)).isSameAs(completed);
	}

	private IdeaAnalysisProgressHandler handler(NaverDatalabClient datalab, IdeaAnalysisProperties properties) {
		NaverResultsCollector collector = new NaverResultsCollector(datalab,
				new NaverSearchAdClient(naverProperties(), this.clock), naverProperties(), this.clock);
		return new IdeaAnalysisProgressHandler(this.records, collector, aiClient(), null, JSON, this.alerts::add,
				this.clock, properties);
	}

	private AiServerClient aiClient() {
		return new AiServerClient(new AiProperties(this.ai.baseUrl(), "", Duration.ofSeconds(3), Duration.ofSeconds(5)));
	}

	private NaverDatalabClient naverDatalab() {
		return new NaverDatalabClient(naverProperties());
	}

	private NaverProperties naverProperties() {
		return new NaverProperties(new NaverProperties.Datalab(this.naver.baseUrl(), "id", "secret", "50000006"),
				new NaverProperties.SearchAd(this.naver.baseUrl(), "1", "key", "secret"), Duration.ofSeconds(3),
				Duration.ofSeconds(5), 8);
	}

	/** 보관소와 기록에 WAITING 작업을 만든다(접수와 같다). */
	private StoredAiJob newJob() {
		StoredAiJob job = this.store
			.add("ai-idea-" + UUID.randomUUID(), "idea_analysis", UUID.randomUUID(), "k-" + UUID.randomUUID(),
					AiJobStatus.WAITING)
			.orElseThrow();
		this.records.add(job.jobId(), "트러플 짜장 봉지라면");
		accept(job);
		return new StoredAiJob(job.jobId(), job.type(), job.companyId(), job.status(), "trace-1", null, job.createdAt(),
				null, null);
	}

	/** 이 작업의 naver-results를 202로 받게 한다(테스트가 덮어쓸 수 있다). */
	private void accept(StoredAiJob job) {
		if (this.ai.requests("POST", naverResultsPath(job)).isEmpty()) {
			this.ai.respond("POST", naverResultsPath(job), 202,
					"{\"jobId\":\"" + job.jobId() + "\",\"type\":\"idea_analysis\",\"status\":\"RUNNING\"}");
		}
	}

	/** WAITING 조회 한 번과 그로 시작된 백그라운드 단계가 끝나기를 기다린다. */
	private void poll(StoredAiJob job) throws InterruptedException {
		this.handler.afterStore(job, waiting(job), REQUEST_ID);
		awaitIdle();
	}

	private void awaitIdle() throws InterruptedException {
		long deadline = System.nanoTime() + 5_000_000_000L;
		while (!this.handler.isIdle() && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
		assertThat(this.handler.isIdle()).isTrue();
		// 실행기가 비어도 마지막 작업의 finally가 막 끝나는 중일 수 있어 단계가 IN_PROGRESS가 아닐 때까지 본다.
		while (this.records.size() > 0 && anyInProgress() && System.nanoTime() < deadline) {
			Thread.sleep(10);
		}
	}

	private boolean anyInProgress() {
		return this.store.jobIds()
			.stream()
			.anyMatch((jobId) -> this.records.stage(jobId).filter((stage) -> stage == NaverStage.IN_PROGRESS).isPresent());
	}

	private static AiJob waiting(StoredAiJob job) {
		return new AiJob(job.jobId(), "idea_analysis", AiJobStatus.WAITING, "trace-1", null, JSON.readTree("""
				{"category":{"id":1,"path":["식품","라면","봉지라면"],"naverCategoryCode":"50001234"},
				 "elements":[{"term":"트러플","type":"ingredient","compoundCandidates":[{"product":"봉지라면","terms":["트러플봉지라면"]}]}],
				 "combinations":[]}
				"""), null);
	}

	private static String naverResultsPath(StoredAiJob job) {
		return "/ai/v1/idea-analyses/" + job.jobId() + "/naver-results";
	}

	private static int count(String text, String needle) {
		int count = 0;
		for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
			count++;
		}
		return count;
	}

}
