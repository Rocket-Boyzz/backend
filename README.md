# rocket

내일의 장 일반 서비스 API(Spring Boot) 시작 템플릿입니다. ecommerce project - rocketboyzz.

## 구성

| 항목 | 값 |
|---|---|
| Spring Boot | 4.1.2 |
| Java | 21 |
| 빌드 | Gradle (Groovy DSL), wrapper 9.8.2 |
| 패키지 | `com.naeilmarket.rocket` |
| DB | PostgreSQL 17, 스키마는 Flyway 마이그레이션(`src/main/resources/db/migration`) |
| 의존성 | Spring Web MVC, Validation, Spring Data JPA, Flyway, PostgreSQL JDBC, Actuator, DevTools, Spring Security·OAuth2 Resource Server(JWT 인증, Nimbus), Spring Security Crypto·Bouncy Castle(scrypt 비밀번호 해시), Testcontainers(테스트) |

## 실행

필요한 것: Java 21, Docker.

1. 환경변수 파일을 만듭니다. `.env`는 커밋하지 않습니다.

   ```bash
   cp .env.example .env
   ```

   `.env`에 값을 채웁니다. `DB_URL`은 `jdbc:postgresql://localhost:<DB_PORT>/<DB_NAME>` 형식입니다. 5432 포트를 이미 쓰고 있으면 `DB_PORT`와 `DB_URL`의 포트를 함께 바꿉니다.

   | 키 | 내용 |
   |---|---|
   | `DB_NAME` | compose가 만드는 DB 이름 |
   | `DB_PORT` | 호스트에 열 포트(비우면 5432) |
   | `DB_URL` | 애플리케이션 JDBC URL |
   | `DB_USERNAME`, `DB_PASSWORD` | DB 계정. compose가 같은 값으로 계정을 만듭니다 |
   | `JWT_SECRET` | JWT 서명 키(HS256). 32바이트 이상. 예: `openssl rand -base64 48` 결과 |
   | `KAKAO_CLIENT_ID`, `KAKAO_CLIENT_SECRET` | 카카오 로그인 REST API 키·Client Secret. 비우면 카카오 로그인은 400 `UNSUPPORTED_PROVIDER` |
   | `NAVER_CLIENT_ID`, `NAVER_CLIENT_SECRET` | 네이버 로그인 Client ID·Secret. 비우면 네이버 로그인 비활성 |
   | `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | Google OAuth 클라이언트 ID·시크릿. 비우면 Google 로그인 비활성 |
   | `OAUTH_ALLOWED_REDIRECT_URIS` | 프론트 소셜 로그인 콜백 주소(쉼표 구분, 정확히 같은 문자열만 허용). 비우면 소셜 로그인 요청을 모두 400으로 거부 |

2. 로컬 PostgreSQL 17을 띄웁니다.

   ```bash
   docker compose up -d
   ```

3. 애플리케이션을 실행합니다. `.env`를 읽어 DB에 접속하고, 기동할 때 Flyway가 아직 적용되지 않은 마이그레이션을 적용합니다.

   ```bash
   ./gradlew bootRun
   ```

배포 환경에서는 `.env` 대신 같은 이름의 환경변수(`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, 소셜 로그인 키·`OAUTH_ALLOWED_REDIRECT_URIS`)를 넣습니다. 소셜 로그인 키는 없어도 기동하고, 키가 없는 제공자만 쓸 수 없습니다. 접속 정보에는 기본값이 없어서 값이 없으면 기동하지 않습니다(`'url' must start with "jdbc"` 오류). `JWT_SECRET`이 없거나 32바이트보다 짧아도 기동하지 않습니다.

DB를 지우고 처음부터 다시 만들려면 `docker compose down -v`로 볼륨까지 지운 뒤 다시 띄웁니다.

| 주소 | 내용 |
|---|---|
| `GET http://localhost:8080/api/v1/hello?name=장보기왕` | 샘플 API |
| `POST http://localhost:8080/api/v1/hello` (`{"name":"장보기왕"}`) | 요청 본문 검증 샘플 |
| `http://localhost:8080/actuator/health` | 상태 확인 |
| `POST http://localhost:8080/api/v1/companies` | 기업 가입(비회원). 201 `{ accessToken, tokenType, company: { id, name, maskedBizRegNo } }` + refreshToken 쿠키 |
| `POST http://localhost:8080/api/v1/companies/login` | 기업 로그인(`{ loginId, password }`). 200, 응답은 가입과 같음 |
| `POST http://localhost:8080/api/v1/operators/login` | 운영자 로그인. 200 `{ accessToken, tokenType, operator: { id, loginId } }` + refreshToken 쿠키 |
| `POST http://localhost:8080/api/v1/auth/refresh` | refreshToken 쿠키로 accessToken 재발급. 200 `{ accessToken, tokenType }` |
| `POST http://localhost:8080/api/v1/auth/logout` | refreshToken 쿠키 삭제. 204 |
| `POST http://localhost:8080/api/v1/consumers/oauth/{provider}` | 소비자 소셜 로그인(kakao·naver·google, `{ code, redirectUri, state }`). 기존 소비자 200 `{ accessToken, tokenType, consumer: { id, nickname, ageGroup, gender }, isNew: false, profileComplete: true }` + refreshToken 쿠키, 처음 온 소비자 200 `{ signupToken, isNew: true, profileComplete: false }` |
| `PUT http://localhost:8080/api/v1/consumers/me/profile` | 가입 완료(`Authorization: Bearer {signupToken}`, `{ nickname, ageGroup, gender }`). 200 `{ id, nickname, ageGroup, gender, profileComplete: true, accessToken, tokenType }` + refreshToken 쿠키 |
| `GET http://localhost:8080/api/v1/consumers/me` | 내 계정(소비자). 200 `{ id, nickname, ageGroup, gender, profileComplete: true }` |

테스트:

```bash
./gradlew test
```

DB가 필요한 테스트(`@SpringBootTest`)는 Testcontainers로 `postgres:17` 컨테이너를 띄우므로 Docker가 실행 중이어야 합니다. compose DB가 아니라 테스트용으로 띄운 빈 컨테이너에 접속합니다. `@WebMvcTest`는 DB 없이 돕니다.

## DB 스키마

- 마이그레이션 파일: `src/main/resources/db/migration/V<번호>__<설명>.sql`. 적용된 파일은 고치지 않고, 바꿀 내용은 다음 번호 파일로 추가합니다.
- 표·컬럼 이름은 camelCase라 SQL에서 큰따옴표로 감쌉니다(`select "productId" from "behaviorEvent"`). JPA는 필드 이름을 그대로 큰따옴표로 쓰도록 설정했습니다(`application.properties`).
- Hibernate는 스키마를 만들지 않고(`ddl-auto=validate`) 엔티티가 마이그레이션 결과와 맞는지만 검사합니다.
- 엔티티를 만들 때는 표 이름과 연관 컬럼 이름을 직접 적습니다. 적지 않으면 클래스 `Consumer`가 표 `"Consumer"`로, 연관 필드가 `consumer_id`로 매핑되어 기동할 때 검사에 실패합니다.
  - `@Table(name = "productDraft")`, `@JoinColumn(name = "companyId")`
- DB 스키마를 바꾸면 Confluence 데이터 스키마 문서도 함께 고칩니다.

## 인증

결정 기록: `docs/adr/2026-10-29-jwt-auth.md`.

- 위 표의 가입·로그인·갱신·로그아웃(소셜 로그인 포함), 샘플 API, `/actuator/health`와 아직 구현 전인 `POST /api/v1/companies/bizno-check`만 인증 없이 부릅니다. 나머지는 `Authorization: Bearer {accessToken}`이 필요합니다.
- 예외: 가입 완료 `PUT /api/v1/consumers/me/profile`만 가입용 토큰(signupToken, 10분)도 받습니다. signupToken을 다른 경로에 보내면 401입니다. 이미 가입한 소비자의 accessToken으로 부르면 409 `CONFLICT`입니다.
- accessToken은 30분, refreshToken은 14일입니다(`rocket.jwt.*`). refreshToken은 HttpOnly·Secure·SameSite=Lax 쿠키(Path=`/api/v1/auth`)로만 주고, 갱신 때는 accessToken만 새로 줍니다.
- 토큰이 없거나 만료·잘못됐으면 401 `UNAUTHORIZED`(공통 오류 형식)입니다.
- 컨트롤러에서 로그인한 계정은 `@AuthenticationPrincipal AuthenticatedAccount account`로 받습니다(`id`, `role`). 역할·소유 확인은 아래 「권한」을 따릅니다.
- 테스트는 `src/test/resources/config/application.properties`의 테스트 전용 서명 키를 씁니다.

## 권한 (역할·소유 확인)

결정 기록: `docs/adr/2026-10-29-role-access-rules.md`. 근거는 API 명세서 §3 역할별 사용 범위·§13, ADR-009.

### 1단계: 경로별 역할 규칙 (`common/security/RoleAccessRules.java`)

Spring Security가 컨트롤러보다 먼저 역할을 거릅니다. 아직 구현되지 않은 API의 경로에도 규칙을 먼저 두었으므로, 아래 경로에 새 API를 만들면 역할 확인은 따로 할 필요가 없습니다. 경로는 모두 `/api/v1` 아래이고, `/**`는 접두 경로 자체와 그 아래 전부입니다. 역할 영역은 메서드와 관계없이 경로로 나눕니다.

| 경로 | 비회원 | 소비자 | 기업 | 운영자 | 역할이 맞지 않을 때 |
|---|---|---|---|---|---|
| `POST /consumers/oauth/{provider}`, `POST /companies/bizno-check`, `POST /companies`, `POST /companies/login`, `POST /operators/login`, `POST /auth/refresh`, `POST /auth/logout` | 가능 | 가능 | 가능 | 가능 | - (공개 경로, 토큰을 읽지 않음) |
| `PUT /consumers/me/profile` (#2, 가입 완료) | 401 | 가능(가입용 토큰, 이미 가입한 소비자는 409) | 403 | 403 | `FORBIDDEN` |
| `/consumers/me/**` (#3) | 401 | 가능 | 403 | 403 | `FORBIDDEN` |
| `GET /categories` (#9) | 401 | 가능 | 가능 | 가능 | - |
| `/categories/*/price-stats/**` (#10) | 401 | 403 | 가능 | 403 | `FORBIDDEN` |
| `/idea-analyses/**`, `/product-images/**`, `/product-drafts/**`, `/intro-drafts/**` (#11~18) | 401 | 403 | 가능 | 403 | `FORBIDDEN` |
| `/company/**` (#23·24·31·32) | 401 | 403 | 가능 | 403 | `FORBIDDEN` |
| `/ai-jobs/**` (#33) | 401 | 403 | 가능 | 403 | `FORBIDDEN` |
| `/operator/**` (#19~22) | 401 | 403 | 403 | 가능 | `FORBIDDEN` |
| `/products/**` (#25·26) | 401 | 가능 | 403 | 가능 | `FORBIDDEN` |
| `/virtual-orders/**`, `/events/**` (#27~30) | 401 | 가능 | 403 | 403 | `CONSUMER_ONLY` |
| 그 밖의 경로 | 401 | 가능 | 가능 | 가능 | - (인증만 확인) |

- 비회원(토큰 없음·잘못된 토큰)은 401 `UNAUTHORIZED`, 역할이 맞지 않으면 403입니다. 둘 다 공통 오류 형식과 같은 `requestId`로 나갑니다.
- **새 API를 표에 없는 경로로 만들면 `RoleAccessRules`에 규칙을 추가하고, 이 표와 ADR도 고칩니다.** 추가하지 않으면 로그인한 모든 역할이 부를 수 있습니다.
- 규칙을 바꾸면 `RoleAccessApiTests`의 `rules()`에 경로를 추가해 비회원·역할별 결과를 확인합니다.

### 2단계: 소유 확인 (`common/security/Ownership.java`)

역할이 맞아도 다른 기업·소비자의 자원일 수 있습니다. 경로로는 알 수 없으므로 서비스에서 확인합니다.

| 메서드 | 쓰는 곳 | 실패 |
|---|---|---|
| `Ownership.requireCompany(account)` → 기업 ID | 자사 목록 조회·생성(토큰의 기업 ID를 조건·소유자로 씀) | 403 `FORBIDDEN` |
| `Ownership.requireOwnedBy(account, resource.getCompanyId())` | 등록 건·수정본·상품·지표·인사이트·AI 작업 단건 | 403 `FORBIDDEN_COMPANY` |
| `Ownership.requireConsumer(account)` → 소비자 ID | 주문 생성·목록, 이벤트 기록(소비자 ID는 서버가 채움) | 403 `FORBIDDEN` |
| `Ownership.requireOrderOwner(account, order.getConsumerId())` | 가상 주문 상세 | 403 `FORBIDDEN_ORDER` |

```java
@GetMapping("/api/v1/company/products/{productId}/metrics")
MetricsResponse metrics(@PathVariable UUID productId, @AuthenticationPrincipal AuthenticatedAccount account) {
	// 없는 자원은 각 API의 404 코드(명세 오류 표, 아직 ErrorCode에 없으면 API를 만들 때 추가)로 응답한다. 여기서는 공통 NOT_FOUND.
	Product product = products.findById(productId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
	Ownership.requireOwnedBy(account, product.getCompanyId()); // 응답을 만들기 전에
	return metricsService.metricsOf(product);
}

List<ProductDraft> drafts = draftRepository.findByCompanyId(Ownership.requireCompany(account)); // 목록은 조회 조건으로
```

- 소유자는 토큰(`AuthenticatedAccount`)으로만 정합니다. URL 경로·쿼리·요청 본문의 `companyId`·`consumerId`는 쓰지 않습니다. URL의 자원 ID로 DB에서 자원을 읽고, 그 자원에 저장된 소유자 값을 넘깁니다.
- **소유 확인은 자원 데이터를 응답에 싣기 전에 합니다.** AI 서버 호출·쓰기 같은 부수 효과보다도 먼저 합니다. 오류 메시지·`details`에 자원 값을 넣지 않습니다(BR-006, AC-10).
- 목록은 하나씩 걸러 내지 말고 토큰의 계정 ID를 조회 조건으로 씁니다.
- 없는 자원은 각 API의 404 코드, 있지만 남의 것이면 403입니다(명세 오류 표).
- **`Ownership` 호출은 관례로만 강제됩니다.** 경로 규칙과 달리 빠뜨려도 빌드·기존 테스트가 잡지 못합니다. 그래서 기업·소비자 소유 자원을 다루는 기능 API는 완료 기준에 "다른 기업(소비자)의 토큰으로 요청하면 403(`FORBIDDEN_COMPANY`·`FORBIDDEN_ORDER`)이고 응답 본문에 상대 데이터가 없다"는 API 테스트를 넣습니다(예: `RoleAccessApiTests.companyCannotReadOtherCompanyProduct`).

## 소비자 소셜 로그인

결정 기록: `docs/adr/2026-10-29-oauth-social-login.md`(흐름·제공자 엔드포인트 출처·오류 처리), `docs/adr/2026-10-29-consumer-signup-flow.md`.

1. 프론트가 제공자 로그인으로 보내고(state 생성·확인은 프론트), 콜백에서 받은 `code`를 `POST /api/v1/consumers/oauth/{provider}`로 보냅니다. `redirectUri`는 인가 요청에 쓴 값이고 `OAUTH_ALLOWED_REDIRECT_URIS`에 있어야 합니다. 네이버는 `state`도 보냅니다.
2. 백엔드가 client secret으로 제공자 토큰을 받고 사용자 정보 API에서 고유 ID만 읽습니다(카카오 `id`, 네이버 `response.id`, Google `sub`). 제공자 토큰은 저장하지 않고, 이메일·이름 등은 읽지 않습니다.
3. 같은 provider + 고유 ID의 계정이 있으면 로그인(탈퇴 계정 403 `ACCOUNT_WITHDRAWN`), 없으면 `signupToken`을 줍니다. 다른 제공자는 별도 계정입니다.
4. 프로필 입력 화면에서 `PUT /api/v1/consumers/me/profile`(Bearer signupToken)로 가입을 마치면 accessToken과 refreshToken 쿠키를 받습니다.

| 상황 | 응답 |
|---|---|
| 지원하지 않거나 키가 설정되지 않은 제공자 | 400 `UNSUPPORTED_PROVIDER` |
| `code`·`redirectUri` 누락, 허용되지 않은 `redirectUri`, 네이버 `state` 누락, 제공자가 인가 코드를 거부 | 400 `INVALID_INPUT`(`details.fields`) |
| 제공자 장애(연결·제한 시간 초과·5xx·응답 형식 이상) | 500 `INTERNAL_ERROR`(공통 502 코드가 없어서. 재시도 없음, 연결 3초·읽기 5초) |

## 오류 응답

모든 오류는 백엔드 API 명세서의 「공통 오류 형식」으로 나갑니다.

```json
{
  "error": {
    "code": "INVALID_INPUT",
    "message": "입력 값을 확인해 주세요.",
    "requestId": "req_7f3c21a9b0d4",
    "details": { "fields": [{ "field": "name", "reason": "size must be between 0 and 20" }] }
  }
}
```

`reason`은 Bean Validation 기본 메시지라서 JVM 언어 설정에 따라 영어나 한국어로 나옵니다.

- `requestId`는 요청마다 `RequestIdFilter`가 만들고, 응답 헤더 `X-Request-Id`와 로그에도 같은 값을 남깁니다.
- 업무 규칙 오류는 서비스 코드에서 `throw new BusinessException(ErrorCode.XXX)`로 던집니다.
- 기능별 오류 코드(`REQUIRED_FIELD_MISSING`, `FORBIDDEN_COMPANY`, `REVIEW_ALREADY_PENDING` 등)는 API 명세서의 각 API 오류 표를 보고 `ErrorCode`에 추가합니다.

## 구조

```
src/main/resources/db/migration/
└── V1__init_schema.sql                      초기 스키마(표 15개)

src/main/java/com/naeilmarket/rocket/
├── RocketApplication.java
├── controller/HelloController.java        샘플 API (기능 API를 만들면 삭제)
├── consumer/                                소비자 계정·로그인 수단 엔티티, 가입 서비스(ConsumerSignupService),
│                                            소셜 로그인·가입 완료·내 계정 API(ConsumerController)
│   └── oauth/                               제공자 클라이언트(카카오·네이버·Google), 설정(rocket.oauth.*)
├── company/                                 기업 계정 엔티티, 가입·로그인 API(CompanyController)·서비스, 사업자등록번호 형식·마스킹
├── operator/                                운영자 계정 엔티티, 로그인 API(OperatorController)·서비스
├── auth/                                    토큰 갱신·로그아웃 API(AuthController), 갱신 때 계정 상태 확인(TokenRefreshService)
└── common/
    ├── error/ErrorCode.java                 공통·기능별 오류 코드와 HTTP 상태
    ├── error/BusinessException.java         업무 규칙 위반 예외
    ├── error/ErrorResponse.java             { "error": { ... } } 응답 형식
    ├── error/GlobalExceptionHandler.java    예외 → 공통 오류 형식
    ├── persistence/UniqueConstraints.java   UNIQUE 제약 위반 → 업무 오류 코드 변환용
    ├── security/PasswordHashConfig.java     scrypt PasswordEncoder
    ├── security/PasswordHasher.java         해시 계산·검증, 동시 계산 수 제한(rocket.password-hash.max-concurrent)·대기 상한(max-wait, 넘으면 429), 로그인용 더미 해시 비교
    ├── security/SecurityConfig.java         Spring Security 설정(공개 경로, Bearer 인증, 401·403 공통 오류 형식)
    ├── security/RoleAccessRules.java        경로별 역할 규칙, 역할 불일치 403 코드(FORBIDDEN·CONSUMER_ONLY)
    ├── security/Ownership.java              토큰 계정으로 소유 확인(FORBIDDEN_COMPANY·FORBIDDEN_ORDER)
    ├── security/JwtTokenService.java        JWT 발급·검증(access·refresh·signup), JwtProperties(rocket.jwt.*)
    ├── security/AuthTokenIssuer.java        로그인·가입 응답의 accessToken과 refreshToken 쿠키
    ├── security/AuthenticatedAccount.java   인증된 계정(id, role). AccountRole: consumer·company·operator
    └── web/RequestIdFilter.java             requestId 발급, X-Request-Id 헤더
```

## 다음 단계

설계 문서(데이터 스키마·아키텍처) 기준으로 다음 의존성이 더 필요합니다.

- Spring Data Redis(AI 작업 상태·중복 요청 방지), RestClient(AI 서버 호출)
- S3 업로드(AWS SDK)
