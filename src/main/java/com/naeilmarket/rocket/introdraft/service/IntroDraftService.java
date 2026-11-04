package com.naeilmarket.rocket.introdraft.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import org.springframework.stereotype.Service;

import com.naeilmarket.rocket.ai.client.AiServerClient;
import com.naeilmarket.rocket.aijob.persistence.AiJobEntry;
import com.naeilmarket.rocket.aijob.service.AiJobService;
import com.naeilmarket.rocket.category.entity.Category;
import com.naeilmarket.rocket.category.persistence.CategoryRepository;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.introdraft.dto.IntroDraftRequest;
import com.naeilmarket.rocket.productdraft.service.ProductInputRules;

import static com.naeilmarket.rocket.productdraft.service.ProductInputRules.field;
import static com.naeilmarket.rocket.productdraft.service.ProductInputRules.isAbsent;
import static com.naeilmarket.rocket.productdraft.service.ProductInputRules.isBlank;

/**
 * 상품 설명 초안 생성 접수(API 명세서 §6 {@code POST /intro-drafts}, ROC-196, docs/adr/2026-11-04-intro-draft-and-ai-jobs.md).
 * 입력을 수정본 저장과 같은 규칙({@link ProductInputRules})으로 검사하고, 카테고리 ID를 세부 카테고리 이름으로 바꿔 AI 서버
 * {@code POST /ai/v1/intro-drafts}에 접수한 뒤 AI 작업({@code intro_draft})을 만든다.
 *
 * <p>초안·결과는 DB에 저장하지 않는다(ADR-007). 중복 요청을 막지 않는다(ADR-043 결정 4는 인사이트만). 금지어가 든 초안을 다시 만들게
 * 하지 않는다(ADR-014). 결과는 작업 조회가 AI가 준 그대로 돌려준다.
 */
@Service
public class IntroDraftService {

	/** 작업 종류. 접수·조회 응답의 {@code type}이다(명세서 §6). */
	public static final String TYPE = "intro_draft";

	/** AI 서버 경로({@code /ai/v1} 뒤). 사용자 입력을 넣지 않는 상수다. */
	static final String AI_PATH = "/intro-drafts";

	private final CategoryRepository categories;

	private final AiJobService aiJobs;

	private final AiServerClient aiServerClient;

	public IntroDraftService(CategoryRepository categories, AiJobService aiJobs, AiServerClient aiServerClient) {
		this.categories = categories;
		this.aiJobs = aiJobs;
		this.aiServerClient = aiServerClient;
	}

	/**
	 * 검사 순서(앞에서 걸린 하나만 응답): 로그인 안 함 401·기업 아님 403 → 필수값 누락(name·categoryId·price·unitLabel·keyFeatures
	 * 중 빠진 항목 모두) → 가격·카테고리가 정수가 아니거나 전체 중량 형식이 틀림(400 {@code INVALID_INPUT}, 틀린 항목 모두) → 테스트 가격 →
	 * 키워드 개수 → 카테고리(400 {@code INVALID_INPUT}) → 작업 자리(429) → AI 접수(오류는 그대로 전달).
	 * @param requestId 이 요청의 requestId. AI 접수에 {@code X-Request-Id}로 넘긴다
	 */
	public AiJobEntry submit(AuthenticatedAccount account, IntroDraftRequest request, String requestId) {
		UUID companyId = Ownership.requireCompany(account);
		AiIntroDraftRequest body = validate((request != null) ? request : IntroDraftRequest.EMPTY);
		return this.aiJobs.create(companyId, TYPE, () -> this.aiServerClient.submit(AI_PATH, body, requestId));
	}

	private AiIntroDraftRequest validate(IntroDraftRequest input) {
		List<Map<String, String>> missing = new ArrayList<>();
		if (isBlank(input.name())) {
			missing.add(field("name", ProductInputRules.NAME_REQUIRED));
		}
		if (isAbsent(input.categoryId())) {
			missing.add(field("categoryId", ProductInputRules.CATEGORY_REQUIRED));
		}
		if (isAbsent(input.price())) {
			missing.add(field("price", ProductInputRules.PRICE_REQUIRED));
		}
		if (isBlank(input.unitLabel())) {
			missing.add(field("unitLabel", ProductInputRules.UNIT_LABEL_REQUIRED));
		}
		if (isBlank(input.keyFeatures())) {
			missing.add(field("keyFeatures", ProductInputRules.KEY_FEATURES_REQUIRED));
		}
		if (!missing.isEmpty()) {
			throw ProductInputRules.requiredFieldMissing(missing);
		}

		// 소수·문자열을 정수로 바꾸지 않는다. 전체 중량은 선택이라 있을 때만 형식을 본다.
		List<Map<String, String>> invalidNumbers = new ArrayList<>();
		if (!input.categoryId().isInt()) {
			invalidNumbers.add(field("categoryId", ProductInputRules.CATEGORY_NOT_INTEGER));
		}
		if (!input.price().isInt()) {
			invalidNumbers.add(field("price", ProductInputRules.PRICE_NOT_INTEGER));
		}
		Optional<BigDecimal> totalAmount = Optional.empty();
		if (!isAbsent(input.totalAmount())) {
			totalAmount = ProductInputRules.parseTotalAmount(input.totalAmount());
			if (totalAmount.isEmpty()) {
				invalidNumbers.add(field("totalAmount", ProductInputRules.TOTAL_AMOUNT_INVALID));
			}
		}
		if (!invalidNumbers.isEmpty()) {
			throw ProductInputRules.invalidInput(invalidNumbers);
		}
		int categoryId = input.categoryId().intValue();
		int price = input.price().intValue();

		if (price < ProductInputRules.MIN_TEST_PRICE) {
			throw new BusinessException(ErrorCode.INVALID_TEST_PRICE);
		}

		List<String> keywords = ProductInputRules.cleanKeywords(input.keywords());
		if (keywords.size() > ProductInputRules.MAX_KEYWORDS) {
			throw new BusinessException(ErrorCode.TOO_MANY_KEYWORDS);
		}

		Optional<Category> category = this.categories.findById(categoryId);
		Optional<String> categoryProblem = ProductInputRules.categoryProblem(category);
		if (categoryProblem.isPresent()) {
			throw ProductInputRules.invalidInput(List.of(field("categoryId", categoryProblem.get())));
		}

		String description = isBlank(input.description()) ? null : input.description().strip();
		// 중량 단위는 받지 않고 세부 카테고리의 단위를 쓴다(수정본 저장과 같다, ROC-180). 중량이 없으면 단위도 보내지 않는다.
		return new AiIntroDraftRequest(input.name().strip(), category.get().getName(), price,
				input.unitLabel().strip(), input.keyFeatures().strip(), description, keywords,
				totalAmount.map(IntroDraftService::plainNumber).orElse(null),
				totalAmount.isPresent() ? category.get().getAmountUnit() : null);
	}

	/** 뒤쪽 0을 뺀 값(600.50 → 600.5, 600.00 → 600). 지수 표기(6E+2)가 되지 않게 소수 자릿수를 0 밑으로 내리지 않는다. */
	private static BigDecimal plainNumber(BigDecimal amount) {
		BigDecimal stripped = amount.stripTrailingZeros();
		return (stripped.scale() < 0) ? stripped.setScale(0) : stripped;
	}

	/**
	 * AI 서버에 보내는 설명 초안 요청 본문. 명세서 AI §5의 {@code companyDescription} 대신 공통 ADR-033의 {@code keyFeatures}를 보낸다.
	 * ai 쪽(ROC-89)과 아직 맞추지 않은 제안 계약이다(ADR 「확인 필요」).
	 *
	 * @param categoryName 세부 카테고리 이름. 카테고리 ID는 보내지 않는다
	 * @param description 기업이 이미 쓴 설명. 없으면 {@code null}
	 * @param keywords 정리한 키워드. 없으면 빈 목록
	 * @param totalAmount 전체 중량. 없으면 {@code null}
	 * @param amountUnit {@code totalAmount}가 있을 때만 카테고리 단위({@code g}·{@code ml}), 아니면 {@code null}
	 */
	@JsonPropertyOrder({ "name", "categoryName", "price", "unitLabel", "keyFeatures", "description", "keywords",
			"totalAmount", "amountUnit" })
	public record AiIntroDraftRequest(String name, String categoryName, int price, String unitLabel,
			String keyFeatures, String description, List<String> keywords, BigDecimal totalAmount,
			String amountUnit) {

		// 기업이 입력한 내용이 로그에 통째로 찍히지 않게 한다.
		@Override
		public String toString() {
			return "AiIntroDraftRequest[categoryName=" + this.categoryName + ", price=" + this.price + ", keywords="
					+ this.keywords.size() + "]";
		}

	}

}
