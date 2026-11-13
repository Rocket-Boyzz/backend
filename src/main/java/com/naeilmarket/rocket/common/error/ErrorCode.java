package com.naeilmarket.rocket.common.error;

import org.springframework.http.HttpStatus;

/**
 * 공통 오류 코드. 기능별 코드(예: REQUIRED_FIELD_MISSING, FORBIDDEN_COMPANY)는
 * 백엔드 API 명세서의 각 API 오류 표를 보고 여기에 추가한다.
 */
public enum ErrorCode {

	INVALID_INPUT(HttpStatus.BAD_REQUEST, "입력 값을 확인해 주세요."),
	UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."),
	FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),
	NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 대상을 찾을 수 없습니다."),
	METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 요청 방식입니다."),
	NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "지원하지 않는 응답 형식입니다."),
	CONFLICT(HttpStatus.CONFLICT, "현재 상태와 맞지 않는 요청입니다."),
	UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 요청 형식입니다."),
	TOO_MANY_REQUESTS(HttpStatus.TOO_MANY_REQUESTS, "요청이 많아 잠시 후 다시 시도해 주세요."),
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),

	// 기능별 코드는 공통 코드 뒤에 둔다. fromStatus가 앞에서부터 찾으므로 같은 상태의 공통 코드가 먼저 나와야 한다.

	// 소비자 가입·프로필 (API 명세서 §4)
	PROFILE_REQUIRED(HttpStatus.BAD_REQUEST, "연령대와 성별을 선택해 주세요. 기업 분석에 집계 단위로만 사용합니다."),
	INVALID_PROFILE_VALUE(HttpStatus.BAD_REQUEST, "연령대 또는 성별 값이 올바르지 않습니다."),
	NICKNAME_TAKEN(HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다."),
	UNSUPPORTED_PROVIDER(HttpStatus.BAD_REQUEST, "지원하지 않는 로그인 제공자입니다."),

	// 기업 가입 (API 명세서 §4). 메시지·details에 비밀번호·사업자등록번호 원문을 넣지 않는다(§13).
	COMPANY_NAME_REQUIRED(HttpStatus.BAD_REQUEST, "회사명을 입력해 주세요."),
	INVALID_BIZ_REG_NO(HttpStatus.BAD_REQUEST, "올바른 사업자등록번호(숫자 10자리)를 입력해 주세요."),
	INVALID_LOGIN_ID(HttpStatus.BAD_REQUEST, "아이디는 영문 소문자·숫자·밑줄 4~20자로 입력해 주세요."),
	PASSWORD_TOO_SHORT(HttpStatus.BAD_REQUEST, "비밀번호는 8자 이상이어야 합니다."),
	PASSWORD_MISMATCH(HttpStatus.BAD_REQUEST, "비밀번호 확인이 일치하지 않습니다."),
	LOGIN_ID_TAKEN(HttpStatus.CONFLICT, "이미 사용 중인 아이디입니다."),
	BIZ_REG_NO_TAKEN(HttpStatus.CONFLICT, "이미 가입된 사업자등록번호입니다."),

	// 로그인·토큰 갱신 (API 명세서 §4). 로그인 실패는 아이디와 비밀번호 중 어느 쪽이 틀렸는지 알려 주지 않는다.
	INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "아이디 또는 비밀번호가 올바르지 않습니다."),
	ACCOUNT_SUSPENDED(HttpStatus.FORBIDDEN, "이용이 정지된 계정입니다."),
	ACCOUNT_WITHDRAWN(HttpStatus.FORBIDDEN, "탈퇴한 계정입니다."),

	// 역할·소유 확인 (API 명세서 §3·§13, 각 API 오류 표). 메시지·details에 다른 기업·소비자의 데이터를 넣지 않는다.
	FORBIDDEN_COMPANY(HttpStatus.FORBIDDEN, "다른 기업의 데이터에는 접근할 수 없습니다."),
	CONSUMER_ONLY(HttpStatus.FORBIDDEN, "소비자 계정만 이용할 수 있습니다."),
	FORBIDDEN_ORDER(HttpStatus.FORBIDDEN, "다른 소비자의 주문에는 접근할 수 없습니다."),

	// 카테고리 가격 참고 (API 명세서 §5 #10 오류 표). 없는 카테고리는 공통 NOT_FOUND, categoryId 형식 오류는 공통 INVALID_INPUT.
	NOT_LEAF_CATEGORY(HttpStatus.BAD_REQUEST, "세부 카테고리(depth 3)가 아닙니다. 가격 참고 정보는 세부 카테고리에서만 볼 수 있습니다."),

	// 1차 아이디어 분석 접수 (API 명세서 §6 POST /idea-analyses, ROC-195). 이름·문구는 AI 서버(ai#72)의 같은 코드와 같다.
	// 앞뒤 공백을 지운 뒤 비었으면 이 코드, 200자를 넘으면 INVALID_INPUT(fields oneLiner).
	ONE_LINER_REQUIRED(HttpStatus.BAD_REQUEST, "한 줄 소개를 입력해 주세요."),

	// 상품 등록 건·수정본 (API 명세서 §6). 다른 기업의 등록 건은 FORBIDDEN_COMPANY.
	INVALID_ENTRY_PATH(HttpStatus.BAD_REQUEST, "등록 경로 값이 올바르지 않습니다."),
	DRAFT_NOT_FOUND(HttpStatus.NOT_FOUND, "등록 건을 찾을 수 없습니다."),
	REQUIRED_FIELD_MISSING(HttpStatus.BAD_REQUEST, "필수 항목을 모두 입력해 주세요."),
	INVALID_TEST_PRICE(HttpStatus.BAD_REQUEST, "테스트 가격은 100원 이상이어야 합니다."),
	TOO_MANY_KEYWORDS(HttpStatus.BAD_REQUEST, "키워드는 최대 10개까지 입력할 수 있습니다."),
	// 승인돼 진열된 등록 건은 수정본 저장·진열 재요청을 받지 않는다(BR-018, ADR-006). 상품을 내려도(hidden) 같다.
	PRODUCT_LISTED(HttpStatus.CONFLICT, "승인된 상품은 내용을 바꾸거나 다시 진열 요청할 수 없습니다."),

	// 진열 요청·심사 (API 명세서 §6·§7). 심사가 없으면 공통 NOT_FOUND, 명세 오류 표에 없는 상태 충돌은 공통 CONFLICT.
	NO_REVISION(HttpStatus.BAD_REQUEST, "저장된 수정본이 없습니다. 상품 정보를 먼저 저장해 주세요."),
	REVIEW_ALREADY_PENDING(HttpStatus.CONFLICT, "이미 심사 대기 중인 진열 요청이 있습니다."),
	REVIEW_ALREADY_DECIDED(HttpStatus.CONFLICT, "이미 심사가 끝난 진열 요청입니다."),
	// 반려 사유는 기업 화면에 그대로 보인다(§7). 앞뒤 공백을 지운 뒤 비었으면 이 코드, 500자를 넘으면 INVALID_INPUT(fields reason).
	REASON_REQUIRED(HttpStatus.BAD_REQUEST, "반려 사유를 입력해 주세요."),

	// 문구 검사 (API 명세서 §6 진열 요청, AIR-004·AC-06). 감지된 표현은 details.hits로 함께 보낸다.
	CONTENT_CHECK_FAILED(HttpStatus.BAD_REQUEST, "최신 수정본에 금지어가 남아 있습니다. 감지된 표현을 고쳐 다시 저장해 주세요."),

	// 상품 이미지 업로드 (API 명세서 §6, ADR-020). 허용 형식·최대 크기는 details(allowedTypes·maxBytes)와 메시지로 함께 안내한다.
	UNSUPPORTED_IMAGE_TYPE(HttpStatus.BAD_REQUEST, "JPG·PNG·WebP 형식의 이미지만 올릴 수 있습니다."),
	IMAGE_TOO_LARGE(HttpStatus.BAD_REQUEST, "이미지 파일이 최대 크기를 넘었습니다."),
	// 공통 502 코드가 없어 fromStatus(502)는 이 코드를 찾지만, 상태를 가진 Spring MVC 예외의 5xx는 GlobalExceptionHandler가
	// 500 INTERNAL_ERROR로 돌려주므로(docs/adr/2026-10-28-unlisted-http-status.md) 이 코드는 업로드 실패에만 쓰인다.
	UPLOAD_FAILED(HttpStatus.BAD_GATEWAY, "이미지를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요."),

	// 자사 상품 내리기 (API 명세서 §7, FR-048). 내린 상품을 다시 진열하는 요청(listed)도 이 코드다(재진열 없음, ROC-131).
	INVALID_STATUS(HttpStatus.BAD_REQUEST, "상품은 내리기(hidden)만 할 수 있습니다."),

	// 행동 이벤트 (API 명세서 §9). details.eventIds에 문제가 된 이벤트 id 목록(문자열 배열)을 담는다.
	INVALID_EVENT(HttpStatus.BAD_REQUEST, "행동 이벤트에 빠진 필수 값이나 허용되지 않은 값이 있습니다."),
	// 장보기 상품 (API 명세서 §8). 없는 상품과 진열되지 않은(hidden) 상품을 구분하지 않는다.
	PRODUCT_NOT_FOUND(HttpStatus.NOT_FOUND, "상품을 찾을 수 없습니다."),

	// 가상 주문 (API 명세서 §8). 다른 소비자의 주문은 FORBIDDEN_ORDER(위 역할·소유 확인).
	ORDER_NOT_FOUND(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다."),
	PRODUCT_NOT_LISTED(HttpStatus.BAD_REQUEST, "진열 중이 아닌 상품입니다."),
	INVALID_QUANTITY(HttpStatus.BAD_REQUEST, "수량은 1개부터 99개까지 주문할 수 있습니다."),

	// 가격 평가 저장 (ROC-314, docs/adr/2026-11-12-price-rating.md, 명세 §8에 없는 제안 코드). 같은 상태의 공통 코드(NOT_FOUND·INVALID_INPUT·
	// CONFLICT)보다 뒤에 두어 fromStatus가 공통 코드를 고른다.
	// 주문에 없는 상품(없는 상품 ID 포함). 주문 품목이 아니면 상품이 있어도 이 코드다.
	ORDER_ITEM_NOT_FOUND(HttpStatus.NOT_FOUND, "주문에 없는 상품입니다."),
	// 기존 상품(productType existing)은 가격 평가 대상이 아니다. 평가 대상은 테스트 상품(upcoming)뿐이다.
	PRICE_RATING_NOT_ALLOWED(HttpStatus.BAD_REQUEST, "기존 상품은 가격 평가를 할 수 없습니다."),
	// 같은 주문·상품에는 한 번만 평가한다. 값이 같아도 다르면 항상 이 코드이고, details.rating에 이미 저장된 평가를 담는다.
	PRICE_RATING_ALREADY_SUBMITTED(HttpStatus.CONFLICT, "이미 가격 평가를 제출했습니다."),

	// 대시보드 지표 (API 명세서 §10 "기간이 잘못됨"). 날짜 형식 오류·시작일이 종료일보다 늦음. 틀린 항목은 details.fields(from·to).
	INVALID_RANGE(HttpStatus.BAD_REQUEST, "조회 기간이 올바르지 않습니다. 날짜는 YYYY-MM-DD로, 시작일은 종료일보다 늦지 않게 입력해 주세요."),

	// 기업 상품 월드컵 (공통 ADR-070 제안, docs/adr/2026-11-12-company-world-cup-api.md, ROC-287). 없는 월드컵은 소비자 월드컵 API(ROC-288)와
	// 같은 코드를 쓴다. 다른 기업의 월드컵은 FORBIDDEN_COMPANY(위 역할·소유 확인).
	WORLD_CUP_NOT_FOUND(HttpStatus.NOT_FOUND, "월드컵을 찾을 수 없습니다."),
	// 후보는 정확히 8개다(공통 ADR-070). details에 required(8)·actual(받은 개수)을 담는다.
	WORLD_CUP_CANDIDATE_COUNT(HttpStatus.BAD_REQUEST, "후보를 8개 선택해 주세요."),
	// 중복된 상품, 없거나 진열 중이 아니거나 다른 기업의 테스트 상품, 자사 테스트 상품이 하나도 없는 경우. details.reason으로 구분하고
	// 쓸 수 없는 상품은 details.productIds에 요청 순서로 담는다(없는·내린·다른 기업의 상품은 서로 구분하지 않는다).
	INVALID_WORLD_CUP_CANDIDATE(HttpStatus.BAD_REQUEST,
			"후보로 쓸 수 없는 상품이 있습니다. 진열 중인 서로 다른 상품 8개를 고르고 자사 테스트 상품을 1개 이상 넣어 주세요."),
	// 소비자 우승 결과 저장 (ROC-289, docs/adr/2026-11-12-consumer-world-cup-api.md). 닫힌(closed) 월드컵에는 결과를 저장하지 않는다.
	// 같은 상태의 공통 코드 CONFLICT보다 뒤에 두어 fromStatus(409)는 CONFLICT를 고른다. 이미 저장된 결과 id의 재전송은 오류가 아니라 202 duplicates다.
	WORLD_CUP_CLOSED(HttpStatus.CONFLICT, "종료된 월드컵이라 결과를 저장할 수 없습니다."),

	// AI 인사이트 접수·작업 조회 (API 명세서 §11·§12, 공통 ADR-040·043, ROC-186).
	// NO_DATA: 고른 기간에 고유 조회자가 0명이라 AI에 요청하지 않는다(소표본은 거절하지 않는다, ADR-039). 코드 이름·문구는 명세서 §11이 정했다.
	// 공통 422 코드가 없어 fromStatus(422)가 이 코드를 찾으면 상태를 가진 Spring MVC 예외의 422가 NO_DATA로 나가므로 fromStatus가 건너뛴다.
	NO_DATA(HttpStatus.UNPROCESSABLE_ENTITY, "아직 수집된 반응이 없습니다."),
	// JOB_NOT_FOUND: backend가 보관하는 AI 작업이 없거나 보관 기간(rocket.ai.jobs.ttl)이 지났거나 서버가 재시작됐다(공통 ADR-043).
	// AI 서버가 같은 code로 보내는 404도 있어, 이 enum을 거치지 않고 ForwardedErrorException으로 나가는 경우와 code가 같다.
	JOB_NOT_FOUND(HttpStatus.NOT_FOUND, "작업이 없거나 보관 기간이 지났습니다."),

	// AI 서버 호출 (AI 서버 API 명세서 §3, 공통 ADR-011·014, docs/adr/2026-11-04-ai-server-client.md). AI가 공통 오류 형식으로 돌려준
	// 오류(JOB_NOT_FOUND·AI_BUDGET_EXCEEDED 등)는 이 enum을 거치지 않고 ForwardedErrorException으로 code 그대로 나간다.
	// 연결 실패·주소 미설정·형식을 알 수 없는 응답·서비스 간 인증 실패(AI의 401·403)는 모두 이 코드다. 원인은 서버 로그에만 남긴다.
	AI_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AI 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요."),
	// AI 서버가 읽기 제한 시간(rocket.ai.read-timeout) 안에 응답하지 않았다. 코드 이름은 제안이다(명세에 504 코드 이름이 없음).
	AI_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "AI 서버 응답이 늦어지고 있습니다. 잠시 후 다시 시도해 주세요."),

	// 대표 이미지 생성 요청 (ai ADR 2026-11-12 대표 이미지 생성 §3, 공통 ADR-072 제안, ROC-303). 같은 상태의 공통 코드(CONFLICT·TOO_MANY_REQUESTS)가 앞에 있어
	// fromStatus는 계속 공통 코드를 고른다. 횟수·상한 값은 details(maxAttempts·limit)로 함께 보낸다.
	IMAGE_GENERATION_LIMIT(HttpStatus.CONFLICT, "대표 이미지는 처음 만들기와 다시 만들기를 합쳐 최대 3번까지 만들 수 있습니다."),
	IMAGE_INPUT_UNCHANGED(HttpStatus.CONFLICT, "상품 정보를 바꾸면 대표 이미지를 다시 만들 수 있습니다."),
	IMAGE_GENERATION_DAILY_LIMIT(HttpStatus.TOO_MANY_REQUESTS, "오늘 만들 수 있는 대표 이미지 횟수를 모두 사용했습니다. 내일 다시 시도해 주세요."),
	IMAGE_GENERATION_IN_PROGRESS(HttpStatus.CONFLICT, "대표 이미지를 만드는 중입니다. 잠시 후 결과를 확인해 주세요.");

	private final HttpStatus status;

	private final String message;

	ErrorCode(HttpStatus status, String message) {
		this.status = status;
		this.message = message;
	}

	public HttpStatus status() {
		return this.status;
	}

	public String message() {
		return this.message;
	}

	/**
	 * 상태 코드에 대응하는 공통 코드. 대응하는 코드가 없으면 {@code null}.
	 */
	public static ErrorCode fromStatus(int status) {
		for (ErrorCode code : values()) {
			if (code.status.value() == status && code != NO_DATA) {
				return code;
			}
		}
		return null;
	}

}
