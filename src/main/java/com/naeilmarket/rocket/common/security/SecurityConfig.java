package com.naeilmarket.rocket.common.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.HandlerExceptionResolver;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.web.RequestIdFilter;

/**
 * 인증 설정(ADR-008, ADR 2026-10-29-jwt-auth).
 *
 * <ul>
 * <li>세션을 두지 않는다(STATELESS). 인증은 {@code Authorization: Bearer {accessToken}}만 본다.</li>
 * <li>formLogin·httpBasic·Spring Security 기본 로그아웃은 끈다. 로그인·로그아웃은 각 API가 맡는다.</li>
 * <li>CSRF 보호는 끈다. 인증 정보가 쿠키가 아니라 헤더라 다른 사이트가 대신 실어 보낼 수 없다.
 * 쿠키를 쓰는 {@code /auth/refresh}는 refreshToken 쿠키의 SameSite=Lax로 다른 사이트의 POST에 쿠키가 실리지 않게 하고,
 * 응답(accessToken)은 CORS 없이 다른 사이트가 읽을 수 없다.</li>
 * <li>공개 경로 밖은 인증만 확인한다. 역할별 접근 제어는 ROC-110에서 붙인다.</li>
 * <li>401·403이 필터에서 나도 {@link com.naeilmarket.rocket.common.error.GlobalExceptionHandler}를 거쳐
 * 공통 오류 형식으로 응답한다. requestId는 Security보다 먼저 도는 RequestIdFilter가 만든다.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(JwtProperties.class)
public class SecurityConfig {

	private static final Logger logger = LoggerFactory.getLogger(SecurityConfig.class);

	/**
	 * 인증 없이 부를 수 있는 경로. 이 경로에서는 Authorization 헤더를 읽지 않는다.
	 */
	static final RequestMatcher PUBLIC_PATHS = new OrRequestMatcher(List.of(
			PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/api/v1/companies"),
			PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/api/v1/companies/login"),
			PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/api/v1/operators/login"),
			PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/api/v1/auth/refresh"),
			PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/api/v1/auth/logout"),
			// 템플릿 샘플 API
			PathPatternRequestMatcher.pathPattern("/api/v1/hello/**"),
			PathPatternRequestMatcher.pathPattern(HttpMethod.GET, "/actuator/health/**")));

	@Bean
	JwtTokenService jwtTokenService(JwtProperties properties) {
		return new JwtTokenService(properties);
	}

	// Bean으로 두면 Spring Boot가 임시 사용자(InMemoryUserDetailsManager)와 생성 비밀번호 로그를 만들지 않는다.
	@Bean
	JwtDecoder jwtDecoder(JwtTokenService tokens) {
		return tokens.accessTokenDecoder();
	}

	/**
	 * 인증이 없거나 토큰이 잘못됐을 때. 만료·서명 불일치·형식 오류·typ 불일치 모두 같은 401로 응답하고,
	 * 이유는 DEBUG 로그에만 남긴다(토큰 원문은 남기지 않는다).
	 */
	@Bean
	AuthenticationEntryPoint authenticationEntryPoint(
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
		return (request, response, ex) -> {
			logger.debug("Authentication failed: {}", ex.getMessage());
			respond(exceptionResolver, request, response, ErrorCode.UNAUTHORIZED);
		};
	}

	/**
	 * 인증은 됐지만 권한이 없을 때. 역할별 규칙은 ROC-110에서 붙인다.
	 */
	@Bean
	AccessDeniedHandler accessDeniedHandler(
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
		return (request, response, ex) -> respond(exceptionResolver, request, response, ErrorCode.FORBIDDEN);
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder jwtDecoder,
			AuthenticationEntryPoint entryPoint, AccessDeniedHandler accessDeniedHandler) throws Exception {
		http.sessionManagement((session) -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.csrf(AbstractHttpConfigurer::disable)
			.formLogin(AbstractHttpConfigurer::disable)
			.httpBasic(AbstractHttpConfigurer::disable)
			.logout(AbstractHttpConfigurer::disable)
			.requestCache(AbstractHttpConfigurer::disable)
			.authorizeHttpRequests((authorize) -> authorize
				// 오류 페이지 전달(ERROR dispatch)은 원래 요청에서 이미 인증을 확인했다. 막으면 원래 오류 대신 401이 나간다.
				.dispatcherTypeMatchers(DispatcherType.ERROR)
				.permitAll()
				.requestMatchers(PUBLIC_PATHS)
				.permitAll()
				.anyRequest()
				.authenticated())
			.oauth2ResourceServer((resourceServer) -> resourceServer.bearerTokenResolver(bearerTokenResolver())
				.authenticationEntryPoint(entryPoint)
				.accessDeniedHandler(accessDeniedHandler)
				.jwt((jwt) -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(authenticationConverter())))
			.exceptionHandling((exceptions) -> exceptions.authenticationEntryPoint(entryPoint)
				.accessDeniedHandler(accessDeniedHandler));
		return http.build();
	}

	/**
	 * 공개 경로에서는 토큰을 읽지 않는다. 만료된 accessToken을 함께 보낸 갱신·로그인 요청이
	 * 토큰 검증 실패(401)로 막히지 않게 하기 위해서다.
	 */
	private static BearerTokenResolver bearerTokenResolver() {
		DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
		return (request) -> PUBLIC_PATHS.matches(request) ? null : delegate.resolve(request);
	}

	/**
	 * 검증을 마친 accessToken을 {@link AuthenticatedAccount} 주체로 바꾼다.
	 * 권한에는 {@code ROLE_CONSUMER}·{@code ROLE_COMPANY}·{@code ROLE_OPERATOR}를 하나 넣어 둔다(역할 검사는 ROC-110).
	 */
	private static Converter<Jwt, AbstractAuthenticationToken> authenticationConverter() {
		return (jwt) -> {
			AuthenticatedAccount account = JwtTokenService.toAccount(jwt);
			return UsernamePasswordAuthenticationToken.authenticated(account, null,
					List.of(new SimpleGrantedAuthority("ROLE_" + account.role().name())));
		};
	}

	/**
	 * GlobalExceptionHandler를 거쳐 공통 오류 형식으로 응답한다. 처리하지 못하면(예: 이 설정만 쓰는 테스트처럼
	 * 해당 ControllerAdvice가 없는 구성) 같은 형식을 직접 쓴다. sendError로 넘기면 /error 페이지가 다른 형식으로 응답한다.
	 */
	private static void respond(HandlerExceptionResolver exceptionResolver, HttpServletRequest request,
			HttpServletResponse response, ErrorCode code) throws IOException {
		if (exceptionResolver.resolveException(request, response, null, new BusinessException(code)) == null) {
			writeError(request, response, code);
		}
	}

	/**
	 * 공통 오류 형식 {@code { "error": { code, message, requestId, details: {} } }}를 직접 쓴다.
	 * 문자열은 ErrorCode 이름·메시지와 서버가 만든 requestId뿐이지만 JSON 이스케이프를 거친다.
	 */
	static void writeError(HttpServletRequest request, HttpServletResponse response, ErrorCode code)
			throws IOException {
		if (response.isCommitted()) {
			return;
		}
		response.resetBuffer();
		response.setStatus(code.status().value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		String requestId = RequestIdFilter.currentRequestId(request);
		String body = "{\"error\":{\"code\":" + jsonString(code.name()) + ",\"message\":" + jsonString(code.message())
				+ ",\"requestId\":" + ((requestId != null) ? jsonString(requestId) : "null") + ",\"details\":{}}}";
		response.getWriter().write(body);
		response.flushBuffer();
	}

	private static String jsonString(String value) {
		StringBuilder json = new StringBuilder(value.length() + 2).append('"');
		for (char c : value.toCharArray()) {
			switch (c) {
				case '"' -> json.append("\\\"");
				case '\\' -> json.append("\\\\");
				default -> {
					if (c < 0x20) {
						json.append(String.format("\\u%04x", (int) c));
					}
					else {
						json.append(c);
					}
				}
			}
		}
		return json.append('"').toString();
	}

}
