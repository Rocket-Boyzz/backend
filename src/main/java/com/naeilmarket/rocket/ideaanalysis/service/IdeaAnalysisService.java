package com.naeilmarket.rocket.ideaanalysis.service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.ai.client.AiJobAccepted;
import com.naeilmarket.rocket.ai.client.AiJobStatus;
import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.ai.job.service.AiJobFailure;
import com.naeilmarket.rocket.ai.job.service.AiJobFailureNotifier;
import com.naeilmarket.rocket.ai.job.service.AiJobLog;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.category.entity.Category;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.error.ForwardedErrorException;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.ideaanalysis.dto.IdeaAnalysisAcceptedResponse;
import com.naeilmarket.rocket.ideaanalysis.dto.IdeaAnalysisRequest;

/**
 * 1차 아이디어 분석 접수(API 명세서 §6 {@code POST /idea-analyses}, ROC-195, ai#72, docs/adr/2026-11-04-idea-analysis.md). 한 줄 소개와
 * 서비스 세부 카테고리 전체를 AI 서버 {@code POST /ai/v1/idea-analyses}에 접수하고, 인사이트·설명 초안과 같은 메모리 보관소({@link AiJobStore})에
 * 작업을 둔다. AI가 분류·요소 분해를 끝내고 {@code WAITING}이 되면 작업 조회가 네이버 단계를 이어 간다({@link IdeaAnalysisProgressHandler}).
 *
 * <p>
 * 지킬 것:
 * <ul>
 * <li>순서: 기업 확인 → 한 줄 소개 검사(400) → 보낼 카테고리 확인(없으면 설정 문제라 AI를 부르지 않고 503) → 보관소 자리(503) → AI 접수 → 보관 →
 * 한 줄 소개 기록 → 202. 설명 초안 접수와 같은 순서다.</li>
 * <li>한 줄 소개: 없거나 공백뿐이면 400 {@code ONE_LINER_REQUIRED}, 앞뒤 공백을 지운 뒤 200자(코드 포인트)를 넘으면 400 {@code INVALID_INPUT}
 * ({@code details.fields} oneLiner). AI 서버의 상한과 같다.</li>
 * <li>AI로 보내는 카테고리: 세부 카테고리(depth 3) 중 네이버 분야 코드가 있는 것 전부, {@code path}는 [대, 중, 소] 이름. 진열 여부({@code isOpen})로
 * 거르지 않는다(수정본 저장도 depth만 본다). 분류는 이 목록 안에서만 고른다.</li>
 * <li>중복 요청을 막지 않는다. 보관소 중복 방지 키는 작업마다 다른 값({@value #DEDUPE_KEY_PREFIX} + jobId)이다.</li>
 * <li>AI 접수의 400 {@code INVALID_INPUT}은 backend 요청 버그라 500 {@code INTERNAL_ERROR}로 바꾸고 AI 원문은 ERROR 로그에만 남긴다(인사이트와
 * 같다). 그 밖의 AI 오류는 그대로 전달한다. 실패하면 보관하지 않는다.</li>
 * <li>접수 응답부터 {@code FAILED}면 여기서 운영자 알림을 한 번 보낸다(설명 초안과 같다).</li>
 * <li>한 줄 소개는 결과에 다시 붙이려고 서버 메모리({@link IdeaAnalysisRecords})에만 둔다. 로그에 남기지 않는다.</li>
 * <li>보관한 직후 {@code AI_JOB_ACCEPTED}를 jobId·requestId·내부 상태({@code WAITING} 그대로)와 함께 남긴다({@link AiJobLog}, ROC-118).</li>
 * </ul>
 */
@Service
public class IdeaAnalysisService {

	/** 작업 종류. 접수·조회 응답의 {@code type}이다(AI 서버와 같다). */
	public static final String TYPE = "idea_analysis";

	/** AI 서버 경로({@code /ai/v1} 뒤). 사용자 입력을 넣지 않는 상수다. */
	static final String AI_PATH = "/idea-analyses";

	/** 보관소 중복 방지 키 앞부분. 뒤에 jobId를 붙여 작업마다 다른 키가 되게 한다(중복 방지 없음). */
	static final String DEDUPE_KEY_PREFIX = "idea_analysis:";

	/** 한 줄 소개 최대 길이(코드 포인트). AI 서버 {@code ONE_LINER_MAX_LENGTH}와 같다. */
	public static final int ONE_LINER_MAX_LENGTH = 200;

	private static final String STATUS_URL_PREFIX = "/api/v1/ai-jobs/";

	/** 경로에 쓸 수 있는 jobId. {@code AiServerClient#getJob}이 받는 모양과 같다. */
	private static final Pattern JOB_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	private static final String AI_INVALID_INPUT = "INVALID_INPUT";

	private static final Logger logger = LoggerFactory.getLogger(IdeaAnalysisService.class);

	private final CategoryRepository categories;

	private final AiJobStore store;

	private final AiServerClient aiServerClient;

	private final AiJobFailureNotifier notifier;

	private final IdeaAnalysisRecords records;

	private final Clock clock;

	IdeaAnalysisService(CategoryRepository categories, AiJobStore store, AiServerClient aiServerClient,
			AiJobFailureNotifier notifier, IdeaAnalysisRecords records, Clock clock) {
		this.categories = categories;
		this.store = store;
		this.aiServerClient = aiServerClient;
		this.notifier = notifier;
		this.records = records;
		this.clock = clock;
	}

	/**
	 * @param requestId 이 요청의 requestId. AI 접수에 {@code X-Request-Id}로 넘긴다
	 * @throws BusinessException 401 {@code UNAUTHORIZED}, 403 {@code FORBIDDEN}, 400 {@code ONE_LINER_REQUIRED}·
	 * {@code INVALID_INPUT}, 503 {@code AI_UNAVAILABLE}(보낼 카테고리 없음·보관소 꽉 참·AI 연결 실패), 504 {@code AI_TIMEOUT}, 500
	 * {@code INTERNAL_ERROR}(AI가 요청을 INVALID_INPUT으로 거절)
	 * @throws ForwardedErrorException AI가 공통 오류 형식으로 준 그 밖의 오류(503 {@code AI_BUDGET_EXCEEDED} 등)
	 */
	public IdeaAnalysisAcceptedResponse submit(AuthenticatedAccount account, IdeaAnalysisRequest request,
			String requestId) {
		UUID companyId = Ownership.requireCompany(account);
		String oneLiner = validateOneLiner((request != null) ? request : IdeaAnalysisRequest.EMPTY);
		List<AiCategory> serviceCategories = serviceCategories(requestId);

		if (!this.store.hasRoom()) {
			logger.warn("AI job store is full of unfinished jobs; rejected the idea analysis request: requestId={} size={}",
					requestId, this.store.size());
			throw new BusinessException(ErrorCode.AI_UNAVAILABLE, AiJobStore.CAPACITY_MESSAGE, Map.of());
		}
		AiJobAccepted accepted = submitToAi(new AiIdeaAnalysisRequest(oneLiner, serviceCategories), requestId);
		StoredAiJob stored = this.store
			.add(accepted.jobId(), TYPE, companyId, DEDUPE_KEY_PREFIX + accepted.jobId(), accepted.status())
			.orElseThrow(() -> {
				// 이미 보관 중인 작업의 ID와 같다. 덮어쓰면 다른 작업(다른 기업 것일 수 있음)이 바뀌므로 보관하지 않는다.
				logger.warn("AI accepted the idea analysis request with a jobId that is already stored; rejected it: requestId={}",
						requestId);
				return new BusinessException(ErrorCode.AI_UNAVAILABLE);
			});
		AiJobLog.accepted(stored, requestId);
		this.records.add(stored.jobId(), oneLiner);
		if (stored.status() == AiJobStatus.FAILED) {
			notifyFailedAtAcceptance(stored, requestId);
		}
		// 작업 조회와 같이 WAITING은 RUNNING으로 보인다(명세 §12 상태 4개).
		AiJobStatus visible = (stored.status() == AiJobStatus.WAITING) ? AiJobStatus.RUNNING : stored.status();
		return new IdeaAnalysisAcceptedResponse(stored.jobId(), TYPE, visible, STATUS_URL_PREFIX + stored.jobId());
	}

	private static String validateOneLiner(IdeaAnalysisRequest request) {
		String oneLiner = request.oneLiner();
		if (oneLiner == null || oneLiner.isBlank()) {
			throw new BusinessException(ErrorCode.ONE_LINER_REQUIRED);
		}
		String stripped = oneLiner.strip();
		if (stripped.codePointCount(0, stripped.length()) > ONE_LINER_MAX_LENGTH) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(), Map.of("fields",
					List.of(Map.of("field", "oneLiner", "reason", "한 줄 소개는 " + ONE_LINER_MAX_LENGTH + "자 이하로 입력해 주세요."))));
		}
		return stripped;
	}

	/**
	 * AI가 분류에 쓸 서비스 세부 카테고리. depth 3인 것을 ID 순서로, 경로는 [대, 중, 소] 이름이다. 부모가 없거나 depth가 맞지 않는 행은 뺀다.
	 * V11부터 네이버 코드는 모든 행에 있고 겹치지 않지만(ROC-227), 코드가 비었거나 앞의 카테고리와 겹치는 행을 빼는 확인은 방어로 남겨 둔다(AI가
	 * id·코드가 겹치는 목록을 400으로 거절한다). 하나도 없으면(카테고리 데이터를 넣지 않은 DB) 운영 데이터 설정 문제라 AI를 부르지 않고 503이다.
	 */
	private List<AiCategory> serviceCategories(String requestId) {
		List<Category> all = this.categories.findAll(Sort.by("id"));
		Map<Integer, Category> byId = new HashMap<>();
		all.forEach((category) -> byId.put(category.getId(), category));
		List<AiCategory> result = new ArrayList<>();
		Set<String> codes = new HashSet<>();
		int skipped = 0;
		for (Category leaf : all) {
			String code = (leaf.getNaverCategoryCode() != null) ? leaf.getNaverCategoryCode().strip() : "";
			if (!leaf.isLeaf() || code.isEmpty()) {
				continue;
			}
			Category middle = byId.get(leaf.getParentCategoryId());
			Category top = (middle != null) ? byId.get(middle.getParentCategoryId()) : null;
			if (middle == null || middle.getDepth() != 2 || top == null || top.getDepth() != 1 || !codes.add(code)) {
				skipped++;
				continue;
			}
			result.add(new AiCategory(leaf.getId(), List.of(top.getName(), middle.getName(), leaf.getName()), code));
		}
		if (skipped > 0) {
			logger.warn("idea analysis skipped leaf categories with a broken tree or a duplicated naver code: requestId={} skipped={}",
					requestId, skipped);
		}
		if (result.isEmpty()) {
			logger.error("idea analysis has no leaf category with a naver category code; check category data: requestId={}",
					requestId);
			throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
		}
		return result;
	}

	private AiJobAccepted submitToAi(AiIdeaAnalysisRequest body, String requestId) {
		AiJobAccepted accepted;
		try {
			accepted = this.aiServerClient.submit(AI_PATH, body, requestId);
		}
		catch (ForwardedErrorException ex) {
			if (ex.getStatus().value() == 400 && AI_INVALID_INPUT.equals(ex.getCode())) {
				// 사용자가 고칠 입력이 아니라 backend가 보낸 요청(카테고리 목록 등)이 틀린 것이다. AI 원문은 화면에 보내지 않는다.
				logger.error("AI rejected the idea analysis request as INVALID_INPUT (backend request bug): requestId={} aiMessage={} aiDetails={}",
						requestId, ex.getMessage(), ex.getDetails());
				throw new BusinessException(ErrorCode.INTERNAL_ERROR);
			}
			throw ex;
		}
		if (!JOB_ID.matcher(accepted.jobId()).matches()) {
			// 경로에 쓸 수 없는 ID는 작업 조회 때 AI를 부를 수 없다. 계약이 어긋난 응답이라 보관하지 않는다.
			logger.warn("AI accepted the idea analysis request with a jobId that cannot be used in a path: requestId={}",
					requestId);
			throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
		}
		return accepted;
	}

	/** 접수 응답부터 FAILED인 작업의 운영자 알림. 설명 초안 접수와 같다. 알림이 실패해도 접수 응답은 준다. */
	private void notifyFailedAtAcceptance(StoredAiJob job, String requestId) {
		AiJobFailure failure = new AiJobFailure(job.jobId(), job.traceId(), job.type(), null, job.attempts(),
				this.clock.instant(), requestId);
		try {
			this.notifier.notifyFailed(failure);
		}
		catch (RuntimeException ex) {
			logger.error("failed to notify the failed AI job: jobId={} requestId={} reason={}", job.jobId(), requestId,
					ex.getClass().getSimpleName());
		}
	}

	/**
	 * AI 서버 {@code POST /ai/v1/idea-analyses} 본문(ai#72 {@code IdeaAnalysisRequest}).
	 * @param oneLiner 앞뒤 공백을 지운 한 줄 소개
	 * @param categories 서비스 세부 카테고리 전체
	 */
	@JsonPropertyOrder({ "oneLiner", "categories" })
	record AiIdeaAnalysisRequest(String oneLiner, List<AiCategory> categories) {

		// 기업이 쓴 소개가 로그에 남지 않게 한다.
		@Override
		public String toString() {
			return "AiIdeaAnalysisRequest[categories=" + this.categories.size() + "]";
		}

	}

	/**
	 * @param id 카테고리 ID
	 * @param path [대분류, 중분류, 세부 카테고리] 이름
	 * @param naverCategoryCode 네이버 쇼핑 분야 코드
	 */
	@JsonPropertyOrder({ "id", "path", "naverCategoryCode" })
	record AiCategory(int id, List<String> path, String naverCategoryCode) {

	}

}
