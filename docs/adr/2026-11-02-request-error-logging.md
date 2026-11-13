# 요청 접근 로그·오류 로그 형식과 민감값 제외

- 상태: 확정
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-106, Confluence 백엔드 API 명세서 §3(요청 추적)·§13 · 공통 ADR-018·ADR-019 · 공통 코드 컨벤션(로그·오류 처리), `2026-10-28-unlisted-http-status.md`, `2026-10-29-jwt-auth.md`, `2026-10-29-oauth-social-login.md`

## 배경
공통 ADR-019는 백엔드가 요청마다 requestId를 만들어 응답 헤더 `X-Request-Id`와 로그에 남기고, 요청·응답 로그에 비밀번호와 사업자등록번호 원문을 남기지 않는다고 정했다. ADR-018은 API 키를 응답·로그에 넣지 않는다고 정했다.
기존 코드는 requestId를 MDC에 넣기만 하고 요청 단위 로그가 없었다. 4xx는 로그 없이 응답만 하고, 5xx만 ERROR를 남겼다. 그래서 프론트가 받은 오류의 requestId로 서버 로그를 찾아도 어떤 요청이 어떤 code로 끝났는지 알 수 없었다.
로그 형식·레벨·보관 기간은 어느 문서에도 없어(에픽 02-01 미정) ROC-106에서 정해야 했다.

## 결정
1. **접근 로그**: 요청이 끝날 때 `access` 로거로 INFO 한 줄을 남긴다(`common/web/AccessLogFilter`).
   - 형식: `GET /api/v1/products 200 12ms`, 오류 응답이면 끝에 ` code=PRODUCT_NOT_FOUND`
   - requestId는 기존 로그 패턴(`logging.pattern.level=%5p [%X{requestId:-}]`)으로 줄 앞에 붙는다. 필터 순서를 `RequestIdFilter` 바로 안쪽(`HIGHEST_PRECEDENCE + 1`)에 두어 MDC가 살아 있을 때 기록한다.
   - 남기는 것: 메서드, 쿼리스트링을 뺀 경로(`getRequestURI`, 디코딩 전 값), 상태, 처리 시간(ms), 오류 code
   - 접근 로그에 남기지 않는 것: 본문, 헤더(Authorization 포함), 쿼리스트링, 쿠키(refreshToken 포함). 경로의 UUID는 남긴다.
   - 이 보장은 기본 로그 레벨(루트 INFO) 기준이다. 아래 8의 로거를 DEBUG·TRACE로 켜면 라이브러리가 요청 URL·인자·SQL 파라미터를 따로 찍을 수 있다.
   - `/actuator` 아래 요청(상태 확인)은 주기적으로 들어와 로그를 불리므로 접근 로그를 INFO 대신 DEBUG로 남긴다. 상태와 관계없이 DEBUG다.
   - 예외가 필터 체인 밖으로 나가면(예외 처리기에 닿기 전 필터에서 난 예외) ERROR와 스택을 requestId와 함께 남기고, 접근 로그 상태는 500으로 적은 뒤 예외를 그대로 던진다.
2. **오류 code 전달**: 오류 응답을 만드는 곳이 code를 요청 속성에 넣고(`AccessLogFilter.recordErrorCode`), 접근 로그가 읽는다. 대상은 `GlobalExceptionHandler.respond`와 Security 단계 401·403 JSON 직접 작성부(`SecurityConfig.writeError`).
3. **4xx**: `GlobalExceptionHandler` 로거로 WARN `code=… reason=…`을 남긴다.
   - `BusinessException`은 예외 메시지(ErrorCode 메시지 또는 서버가 정한 문구)를 남긴다. `details`는 남기지 않는다.
   - 검증 오류는 `reason=예외 클래스 이름 fields=[필드 이름]`만 남긴다. 입력 값과 Bean Validation 거부 문구는 남기지 않는다.
   - Spring MVC 예외(타입 변환 실패, JSON 파싱 오류, 405·406·415, `ResponseStatusException` 등)는 예외 클래스 이름만 남긴다. 메시지에 요청 값이나 본문 일부가 들어가기 때문이다.
   - Security 단계 401·403도 `GlobalExceptionHandler`를 거치므로 같은 WARN이 남는다.
4. **5xx**: ERROR와 스택을 남기고 `code=INTERNAL_ERROR`(또는 `BusinessException`의 5xx code, 예: `UPLOAD_FAILED`)를 함께 남긴다.
   - 스스로 상태를 가진 Spring 예외(`org.springframework.web.ErrorResponse`)는 4xx일 때만 WARN과 상태별 code로 응답한다. 5xx 상태는 `2026-10-28-unlisted-http-status.md`대로 ERROR와 스택을 남기고 500 `INTERNAL_ERROR`로 응답한다.
5. 들어온 `X-Request-Id`는 지금처럼 쓰지 않고 항상 새로 만든다.
6. **기존 로그의 예외 메시지 점검**
   - `SecurityConfig` 인증 실패 DEBUG: 예외 메시지 대신 예외 클래스 이름과 OAuth2 오류 코드(`InvalidBearerTokenException invalid_token`)만 남긴다.
   - `JwtTokenService` 토큰 거부 DEBUG: 예외 클래스 이름(`BadJwtException`·`JwtValidationException`)만 남긴다.
   - 라이브러리 확인 결과(Spring Security 7, Nimbus): 형식 오류·변조·다른 키·`alg` 이상 등 12가지 잘못된 토큰으로 확인한 `NimbusJwtDecoder` 예외 메시지는 `Malformed token`, `Malformed payload`, `Invalid signature`, `Jwt expired at …`, `Unsupported algorithm of none`처럼 고정 문구였고 토큰 원문·서명·payload는 없었다. 다만 헤더 값(`alg`)을 되돌려 주는 문구가 있고, 문구는 라이브러리 버전마다 바뀔 수 있어 메시지를 남기지 않기로 했다.
   - 소셜 로그인(`ConsumerOAuthLoginService`) WARN·INFO는 그대로 둔다. 메시지를 서버가 직접 만들고(제공자·단계·HTTP 상태·허용 문자로 거른 제공자 오류 코드·원인 예외 클래스 이름), 인가 code·토큰·client secret은 넣지 않게 이미 막혀 있다(`2026-10-29-oauth-social-login.md`).
7. 로그 형식은 지금의 텍스트 패턴을 유지한다.
8. **운영에서 켜지 않는 로그 레벨**: 아래 로거는 운영(배포) 환경에서 켜지 않는다. 문제를 볼 때도 로컬·테스트 환경에서만 켠다.
   - `org.springframework.security` DEBUG 이하: `ProviderManager` 등이 라이브러리 예외 메시지를 그대로 찍는다. 확인한 범위에서는 토큰이 없었지만 문구는 버전마다 바뀐다.
   - `org.springframework.web` DEBUG 이하: 요청 URL(쿼리스트링 포함), 요청·응답 본문 객체, TRACE에서는 컨트롤러 인자를 찍는다.
   - `org.hibernate.orm.jdbc.bind` TRACE: SQL 바인딩 값(비밀번호 해시, 사업자등록번호 원문 등)을 그대로 찍는다. 막을 방법이 없어 테스트 확인 대상에서도 뺐다.
   - `org.springframework.web` 출력에 대비해 토큰·비밀번호·사업자등록번호가 든 요청·응답 DTO는 `toString`에서 그 값을 가린다(요청 DTO는 기존부터, 응답 DTO 6개는 ROC-106). 토큰 갱신 API는 refreshToken 쿠키를 문자열 인자로 받지 않고 요청에서 직접 읽는다. 테스트(`RequestLoggingApiTests.doesNotLogSecrets`)는 이 저장소·Spring Security DEBUG와 Spring Web TRACE를 켠 상태에서 민감값이 없는지 확인한다. 다만 MockMvc의 DispatcherServlet은 `org.springframework.test` 로거로 요청 줄(`POST "/api/...?쿼리"`)을 찍어 이 줄은 테스트 범위 밖이다.

## 고려한 대안
- 접근 로그를 `RequestIdFilter` 안에서 함께 기록: 순서는 보장되지만 requestId 발급과 로그 기록의 책임이 섞여 별도 필터로 나눴다.
- 요청·응답 본문을 남기고 민감 필드만 가림: 필드를 하나라도 빠뜨리면 원문이 남고, 새 API마다 가림 목록을 고쳐야 해서 고르지 않았다.
- 4xx도 로그 없이 접근 로그의 code만 남김: code는 남지만 원인(예: 어느 필드가 잘못됐는지, Spring 예외 종류)을 알 수 없어 고르지 않았다.
- Spring Boot 기본 Tomcat 접근 로그(`server.tomcat.accesslog`): 쿼리스트링을 기본으로 남기고 MDC requestId·오류 code를 붙이기 어려워 고르지 않았다.

## 영향
- 바뀌는 것: `common/web/AccessLogFilter`(새 파일), `GlobalExceptionHandler`, `SecurityConfig`, `JwtTokenService`, 토큰 응답 DTO 6개의 `toString`, `AuthController.refresh`의 쿠키 읽는 방식. 모든 요청(`/actuator` 제외)이 INFO 한 줄을 더 남긴다. 401·403·404 등 4xx마다 WARN 한 줄이 생긴다.
- 상태를 가진 Spring 예외의 5xx(예: 502)는 이전에는 같은 상태와 `UPLOAD_FAILED` 같은 code로 나갔고, 이제 500 `INTERNAL_ERROR`로 나간다. 지금 이 경로로 5xx를 내는 Spring MVC 예외는 확인되지 않았다.
- 이미지 업로드 실패(`UPLOAD_FAILED`, 502)는 `ProductImageService`의 ERROR와 `GlobalExceptionHandler`의 ERROR가 함께 남는다.
- 수정해야 할 문서: README 「로그」 절, `2026-10-28-unlisted-http-status.md`에 이 ADR 링크
- 후속 작업: 에픽 02-01에서 로그 수집·보관 정책이 정해지면 형식(JSON)·보관 설정을 다시 맞춘다.

## 확인 필요
- 로그 형식을 JSON(구조화 로그)으로 바꿀지. 수집 도구가 정해지면 정한다.
- 로그 보관 기간과 수집 위치(에픽 02-01).
- OAuth 인가 `code`를 민감값으로 볼지. 지금은 로그에 남지 않게 되어 있지만 공통 규칙(ADR-019)에는 비밀번호·사업자등록번호만 적혀 있다.
- 들어온 `X-Request-Id`를 이어 쓸지(프론트·AI 서버와 같은 값으로 추적할지). 이어 쓰면 형식·길이 검증 규칙이 필요하다.
- 결정 8(운영에서 켜지 않는 로그 레벨)을 설정으로 강제할지. 예: 운영 프로필 설정에 `org.springframework.security`·`org.springframework.web`을 INFO, `org.hibernate.orm.jdbc.bind`를 OFF로 고정. 배포 설정(infra 저장소)과 함께 정한다.
- 결정 8을 프론트·AI 서버에도 적용할 공통 규칙(공통 ADR-019 보완)으로 올릴지.
