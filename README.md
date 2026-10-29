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
| 의존성 | Spring Web MVC, Validation, Spring Data JPA, Flyway, PostgreSQL JDBC, Actuator, DevTools, Spring Security·OAuth2 Resource Server(JWT 인증, Nimbus), Spring Security Crypto·Bouncy Castle(scrypt 비밀번호 해시), AWS SDK for Java v2 S3(이미지 저장), Testcontainers(테스트) |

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
   | `STORAGE_TYPE` | 이미지 저장소 `local`(비우면 기본, `build/local-storage` 폴더) 또는 `s3` |
   | `IMAGE_PUBLIC_BASE_URL` | 이미지 공개 주소 앞부분(예: CloudFront 주소). 응답 `url` = 이 값 + `/` + storageKey. `local`에서는 비워도 됩니다 |
   | `S3_BUCKET`, `S3_REGION` | `s3`일 때 버킷 이름과 리전(예: `ap-northeast-2`) |
   | `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY` | S3 자격 증명. AWS SDK가 **OS 환경변수**(또는 `~/.aws` 프로필, IAM 역할)에서 직접 읽어 `.env`에 써도 전달되지 않습니다. 로컬에서 S3를 쓰려면 셸 환경변수로 넣습니다 |

2. 로컬 PostgreSQL 17을 띄웁니다.

   ```bash
   docker compose up -d
   ```

3. 애플리케이션을 실행합니다. `.env`를 읽어 DB에 접속하고, 기동할 때 Flyway가 아직 적용되지 않은 마이그레이션을 적용합니다.

   ```bash
   ./gradlew bootRun
   ```

배포 환경에서는 `.env` 대신 같은 이름의 환경변수(`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, 이미지 저장소는 `STORAGE_TYPE=s3`·`S3_BUCKET`·`S3_REGION`·`IMAGE_PUBLIC_BASE_URL`)를 넣습니다. S3 자격 증명은 IAM 역할을 권장합니다. `s3`인데 버킷·리전·공개 주소가 비어 있으면 기동하지 않습니다. 접속 정보에는 기본값이 없어서 값이 없으면 기동하지 않습니다(`'url' must start with "jdbc"` 오류). `JWT_SECRET`이 없거나 32바이트보다 짧아도 기동하지 않습니다.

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
| `POST http://localhost:8080/api/v1/product-drafts` | 등록 건 생성(기업, `{ entryPath: analysis\|direct }`). 201 `{ id, entryPath, status, latestProductRevisionId, productId, createdAt }` |
| `GET http://localhost:8080/api/v1/product-drafts?cursor=&size=&status=` | 자사 등록 건 목록(기업). 200 `{ items: [{ id, entryPath, status, name, price, productId, updatedAt }], nextCursor }`. size 기본 20·최대 100 |
| `GET http://localhost:8080/api/v1/product-drafts/{productDraftId}` | 자사 등록 건 상세(기업). 200 `{ id, entryPath, status, productId, latestRevision, latestProductCheck, reviews, updatedAt }` |
| `POST http://localhost:8080/api/v1/product-drafts/{productDraftId}/revisions` | 수정본 저장(기업, 저장할 때마다 새 행). 201 `{ id, revisionNo, productCheck, createdAt }`. `productCheck`는 문구 검사(ROC-129) 전까지 null |
| `POST http://localhost:8080/api/v1/product-images` | 대표 이미지 업로드(기업, `multipart/form-data` 파트 `file` 1개). 201 `{ id, imageType: upload, mimeType, byteSize, url, createdAt }`. JPG·PNG·WebP(내용·최소 구조로 판정), 최대 5MB |

상품 등록 건 API의 범위·검증 순서·목록 페이지네이션(임시)은 `docs/adr/2026-10-29-product-draft-api.md`에 있습니다.

이미지 업로드의 형식·구조 판정·크기 설정·저장소(local·s3)·storageKey(`product-images/{imageId}.{jpg|png|webp}`, 공개 URL에 기업 ID를 넣지 않음)·실패 처리는 `docs/adr/2026-10-29-product-image-upload.md`에 있습니다. 로컬 기본 저장소는 `build/local-storage` 폴더에 쓰고(`./gradlew clean`으로 지워짐, 기동 때 WARN 로그), 저장한 이미지를 내려 주는 엔드포인트는 없습니다. S3 호출 시간 상한·재시도는 `rocket.storage.s3.api-call-timeout`(30s)·`api-call-attempt-timeout`(10s)·`max-retries`(2)입니다. 최대 크기(`rocket.product-image.max-bytes`)를 바꾸면 `spring.servlet.multipart.max-file-size`·`max-request-size`도 그보다 크게 함께 바꿉니다.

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

- 위 표의 가입·로그인·갱신·로그아웃, 샘플 API, `/actuator/health`와 아직 구현 전인 `POST /api/v1/consumers/oauth/{provider}`·`POST /api/v1/companies/bizno-check`만 인증 없이 부릅니다. 나머지는 `Authorization: Bearer {accessToken}`이 필요합니다.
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
| `/consumers/me/**` (#2·3) | 401 | 가능 | 403 | 403 | `FORBIDDEN` |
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
├── consumer/                                소비자 계정·로그인 수단 엔티티, 가입 서비스(ConsumerSignupService)
├── company/                                 기업 계정 엔티티, 가입·로그인 API(CompanyController)·서비스, 사업자등록번호 형식·마스킹
├── operator/                                운영자 계정 엔티티, 로그인 API(OperatorController)·서비스
├── auth/                                    토큰 갱신·로그아웃 API(AuthController), 갱신 때 계정 상태 확인(TokenRefreshService)
├── category/                                카테고리 엔티티(읽기 전용)
├── productimage/                            대표 이미지 업로드 API(ProductImageController)·서비스, 이미지 엔티티,
│   │                                        내용(매직 바이트·최소 구조)으로 형식 판정(ImageFormat), 최대 크기 설정(rocket.product-image.*)
│   └── storage/                             저장소 추상화 ImageStorage, local(폴더)·s3(AWS SDK) 구현, rocket.storage.* 설정
├── productdraft/                            상품 등록 건 API(ProductDraftController)·서비스, 등록 건·수정본 엔티티,
│                                            문구 검사·심사 엔티티(상세 조회용 읽기), 목록 커서(ProductDraftCursor, 임시)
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

- 소비자 OAuth 로그인(ROC-119)
- Spring Data Redis(AI 작업 상태·중복 요청 방지), RestClient(AI 서버 호출)
