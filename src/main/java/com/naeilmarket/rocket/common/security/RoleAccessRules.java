package com.naeilmarket.rocket.common.security;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 경로별 역할 규칙(API 명세서 §3 역할별 사용 범위, §4~§12 호출자, ADR 2026-10-29-role-access-rules).
 *
 * <ul>
 * <li>아직 구현되지 않은 API의 경로도 규칙을 먼저 둔다. 새 API를 그 경로에 만들면 따로 설정하지 않아도 역할이 걸러진다.</li>
 * <li>역할 영역은 메서드와 관계없이 경로 접두로 나눈다. 명세에 없는 메서드는 역할 확인을 통과한 뒤 405·404가 된다.</li>
 * <li>{@code /**}는 접두 경로 자체(예: {@code /api/v1/product-drafts})와 끝에 {@code /}가 붙은 경로도 함께 잡는다.</li>
 * <li>여기에 없는 경로는 인증만 확인한다(SecurityConfig의 {@code anyRequest().authenticated()}). 새 경로를 만들면 이 표에
 * 추가한다.</li>
 * <li>역할은 맞지만 다른 기업·소비자의 자원인지는 경로로 알 수 없다. 서비스에서 {@link Ownership}으로 확인한다.</li>
 * </ul>
 */
public final class RoleAccessRules {

	private static final String API = "/api/v1";

	private static final String CONSUMER = AccountRole.CONSUMER.name();

	private static final String COMPANY = AccountRole.COMPANY.name();

	private static final String OPERATOR = AccountRole.OPERATOR.name();

	/**
	 * 가입용 토큰(signupToken)으로 인증된 주체의 권한 이름({@code ROLE_SIGNUP}). 계정 역할이 아니라 가입 완료 경로에서만 쓴다.
	 */
	public static final String SIGNUP = "SIGNUP";

	/**
	 * 소비자만 쓰는 가상 주문(#27~29)·행동 이벤트(#30)·상품 월드컵 조회와 우승 결과 저장(ROC-288·289, 공통 ADR-070 제안).
	 * 기업·운영자가 부르면 {@code CONSUMER_ONLY}로 거부한다(명세 오류 표). 기업·운영자의 행동은 이벤트·월드컵 결과로 기록하지
	 * 않는다. 기업이 월드컵을 만들고 내리는 API는 {@code /company/world-cups/**}라 {@link #COMPANY_PATHS}가 맡는다.
	 */
	static final RequestMatcher CONSUMER_ONLY_PATHS = new OrRequestMatcher(path("/virtual-orders/**"),
			path("/events/**"), path("/world-cups/**"));

	/**
	 * 가입 완료(#2). 이 경로에서만 가입용 토큰을 인증 수단으로 받는다(SecurityConfig, ADR 2026-10-29-oauth-social-login).
	 * 소비자 accessToken도 통과시켜 컨트롤러가 409 CONFLICT(이미 가입)로 응답한다.
	 */
	public static final RequestMatcher SIGNUP_PROFILE_PATH = path(HttpMethod.PUT, "/consumers/me/profile");

	/**
	 * 내 계정 조회(#3)와 그 밖의 {@code /consumers/me} 하위 경로. 가입 완료(#2, PUT profile)는 {@link #SIGNUP_PROFILE_PATH}가
	 * 먼저 맡는다.
	 */
	static final RequestMatcher CONSUMER_PATHS = path("/consumers/me/**");

	/** 장보기 상품 목록·상세(#25·26). 운영자도 진열 상태 확인용으로 조회한다. */
	static final RequestMatcher SHOPPING_PATHS = path("/products/**");

	/** 카테고리 목록(#9). 로그인한 모든 역할. 하위의 가격 참고 정보는 기업만이라 {@link #COMPANY_PATHS}에 따로 둔다. */
	static final RequestMatcher CATEGORY_LIST_PATH = path(HttpMethod.GET, "/categories");

	/** 상품 등록 도우미(#10~18, 대표 이미지 생성 ROC-303 포함)·자사 상품 관리·대시보드·AI 인사이트(#23·24·31·32)·AI 작업 조회(#33). */
	static final RequestMatcher COMPANY_PATHS = new OrRequestMatcher(path("/categories/*/price-stats/**"),
			path("/idea-analyses/**"), path("/product-images/**"), path("/product-image-generations/**"),
			path("/product-drafts/**"), path("/intro-drafts/**"), path("/company/**"), path("/ai-jobs/**"));

	/** 진열 심사(#19~22). */
	static final RequestMatcher OPERATOR_PATHS = path("/operator/**");

	private RoleAccessRules() {
	}

	/**
	 * 공개 경로 다음, {@code anyRequest()} 앞에 적용한다.
	 */
	public static void apply(
			AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry authorize) {
		authorize.requestMatchers(CONSUMER_ONLY_PATHS)
			.hasRole(CONSUMER)
			.requestMatchers(SIGNUP_PROFILE_PATH)
			.hasAnyRole(CONSUMER, SIGNUP)
			.requestMatchers(CONSUMER_PATHS)
			.hasRole(CONSUMER)
			.requestMatchers(SHOPPING_PATHS)
			.hasAnyRole(CONSUMER, OPERATOR)
			.requestMatchers(CATEGORY_LIST_PATH)
			.authenticated()
			.requestMatchers(COMPANY_PATHS)
			.hasRole(COMPANY)
			.requestMatchers(OPERATOR_PATHS)
			.hasRole(OPERATOR);
	}

	/**
	 * 역할이 맞지 않아 거부할 때 쓸 코드. 가상 주문·행동 이벤트는 {@code CONSUMER_ONLY}, 나머지는 공통 {@code FORBIDDEN}.
	 */
	public static ErrorCode deniedCode(HttpServletRequest request) {
		return CONSUMER_ONLY_PATHS.matches(request) ? ErrorCode.CONSUMER_ONLY : ErrorCode.FORBIDDEN;
	}

	private static RequestMatcher path(String pattern) {
		return PathPatternRequestMatcher.pathPattern(API + pattern);
	}

	private static RequestMatcher path(HttpMethod method, String pattern) {
		return PathPatternRequestMatcher.pathPattern(method, API + pattern);
	}

}
