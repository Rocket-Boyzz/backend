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
| 의존성 | Spring Web MVC, Validation, Spring Data JPA, Flyway, PostgreSQL JDBC, Actuator, Micrometer Prometheus(메트릭 노출), DevTools, Spring Security·OAuth2 Resource Server(JWT 인증, Nimbus), Spring Security Crypto·Bouncy Castle(scrypt 비밀번호 해시), AWS SDK for Java v2 S3(이미지 저장), Testcontainers(테스트) |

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
   | `STORAGE_TYPE` | 이미지 저장소 `local`(비우면 기본, `build/local-storage` 폴더) 또는 `s3` |
   | `IMAGE_PUBLIC_BASE_URL` | 이미지 공개 주소 앞부분(예: CloudFront 주소). 응답 `url` = 이 값 + `/` + storageKey. `local`에서는 비워도 됩니다 |
   | `S3_BUCKET`, `S3_REGION` | `s3`일 때 버킷 이름과 리전(예: `ap-northeast-2`) |
   | `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY` | S3 자격 증명. AWS SDK가 **OS 환경변수**(또는 `~/.aws` 프로필, IAM 역할)에서 직접 읽어 `.env`에 써도 전달되지 않습니다. 로컬에서 S3를 쓰려면 셸 환경변수로 넣습니다 |
   | `AI_BASE_URL`, `AI_SERVICE_TOKEN` | AI 서버 주소(서버 주소만. 예: `http://localhost:8000`, `/ai/v1`은 코드가 붙임)와 서비스 간 인증 토큰. 값은 infra가 넣습니다(infra#22). 비워도 기동하고, 주소가 비면 AI를 부르는 API만 503 `AI_UNAVAILABLE`, 토큰이 비면 `Authorization` 없이 부릅니다 |
   | `NAVER_DATALAB_CLIENT_ID`, `NAVER_DATALAB_CLIENT_SECRET` | 1차 분석의 네이버 데이터랩(쇼핑인사이트) 키(ROC-195). **네이버 API Hub(네이버 클라우드)에서 발급한 API Key ID·API Key**이고 `https://naverapihub.apigw.ntruss.com`으로 부릅니다(ROC-226). 소셜 로그인 `NAVER_CLIENT_*`(네이버 개발자센터)와 다른 키. 비워도 기동하고, 비면 트렌드 항목을 조회하지 않고 `failed`(AUTH)로 보냅니다 |
   | `NAVER_SEARCHAD_CUSTOMER_ID`, `NAVER_SEARCHAD_API_KEY`, `NAVER_SEARCHAD_SECRET_KEY` | 1차 분석의 네이버 검색광고 키(월간 검색 수, 공통 ADR-025). 하나라도 비면 검색 수를 조회하지 않습니다(`searchVolume: []`) |

2. 로컬 PostgreSQL 17을 띄웁니다.

   ```bash
   docker compose up -d
   ```

3. 애플리케이션을 실행합니다. `.env`를 읽어 DB에 접속하고, 기동할 때 Flyway가 아직 적용되지 않은 마이그레이션을 적용합니다.

   ```bash
   ./gradlew bootRun
   ```

배포 환경에서는 `.env` 대신 같은 이름의 환경변수(`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, 소셜 로그인 키·`OAUTH_ALLOWED_REDIRECT_URIS`, 이미지 저장소는 `STORAGE_TYPE=s3`·`S3_BUCKET`·`S3_REGION`·`IMAGE_PUBLIC_BASE_URL`)를 넣습니다. 소셜 로그인 키는 없어도 기동하고, 키가 없는 제공자만 쓸 수 없습니다. S3 자격 증명은 IAM 역할을 권장합니다. `s3`인데 버킷·리전·공개 주소가 비어 있으면 기동하지 않습니다. 접속 정보에는 기본값이 없어서 값이 없으면 기동하지 않습니다(`'url' must start with "jdbc"` 오류). DB 연결 풀(Hikari) 최대 크기는 환경변수가 아니라 `application.properties`의 `spring.datasource.hikari.maximum-pool-size=20`입니다(ROC-319, 기본값 10으로는 dev 부하 테스트에서 연결 대기가 쌓였고, RDS `max_connections` 79에 지금 약 19개를 쓰므로 20으로 올려도 여유가 있습니다). `JWT_SECRET`이 없거나 32바이트보다 짧아도 기동하지 않습니다.
AI 서버 설정(`AI_BASE_URL`·`AI_SERVICE_TOKEN`)은 없어도 기동합니다. 주소가 있는데 http(s) 주소가 아니거나 토큰에 공백·제어 문자가 있으면 기동하지 않습니다.
AI 작업 보관 설정(`rocket.ai.jobs.ttl`=24h, `rocket.ai.jobs.max-entries`=2000)은 환경변수가 아니라 `application.properties`의 임시값입니다(ROC-186, 공통 ADR-043 미정). 보관 기간이 0 이하이거나 최대 수가 1보다 작으면 기동하지 않습니다.

DB를 지우고 처음부터 다시 만들려면 `docker compose down -v`로 볼륨까지 지운 뒤 다시 띄웁니다.

| 주소 | 내용 |
|---|---|
| `GET http://localhost:8080/api/v1/hello?name=장보기왕` | 샘플 API |
| `POST http://localhost:8080/api/v1/hello` (`{"name":"장보기왕"}`) | 요청 본문 검증 샘플 |
| `http://localhost:8080/actuator/health` | 상태 확인 |
| `GET http://localhost:8080/actuator/prometheus` | Prometheus 수집용 메트릭(요청 수·오류·응답 시간 `http_server_requests_seconds_*`, JVM 등). **기본으로 노출하지 않습니다(404, ROC-326).** 환경변수 `ACTUATOR_EXPOSURE=health,info,prometheus`로 켠 환경에서만 열리고, 켜면 인증 없이 부릅니다(ROC-105, 공통 ADR-046). 수집 주소는 `http://backend:8080/actuator/prometheus`입니다(공통 ADR-046 결정 3, `backend`는 infra compose의 서비스 이름). 외부 차단은 infra가 맡습니다(공통 ADR-054, ROC-204). 켠 환경에서 8080으로 직접 닿으면 인증 없이 보이므로, 외부 차단이 확인된 곳에서만 켭니다. 라벨에 사용자 ID·상품 ID 같은 고유값은 없고 `uri`는 `/api/v1/ai-jobs/{jobId}` 같은 템플릿입니다. 오류 수는 별도 메트릭이 아니라 `http_server_requests_seconds_count`의 `status`·`outcome`(예: `outcome="SERVER_ERROR"`)으로 구분합니다. 응답 시간은 3초 기준 구간(`le="3.0"`)도 노출합니다 |
| `POST http://localhost:8080/api/v1/companies/bizno-check` | 기업 가입 1단계(비회원, `{ name, bizRegNo }`). 회사명·사업자등록번호 형식(숫자 10자리)·중복 확인(검증 숫자는 보지 않음, ROC-246). 200 `{ available: true, maskedBizRegNo }`, 계정은 만들지 않음. 오류는 가입과 같은 `COMPANY_NAME_REQUIRED`·`INVALID_BIZ_REG_NO`·409 `BIZ_REG_NO_TAKEN` |
| `POST http://localhost:8080/api/v1/companies` | 기업 가입(비회원). 201 `{ accessToken, tokenType, company: { id, name, maskedBizRegNo } }` + refreshToken 쿠키 |
| `POST http://localhost:8080/api/v1/companies/login` | 기업 로그인(`{ loginId, password }`). 200, 응답은 가입과 같음 |
| `POST http://localhost:8080/api/v1/operators/login` | 운영자 로그인. 200 `{ accessToken, tokenType, operator: { id, loginId } }` + refreshToken 쿠키 |
| `POST http://localhost:8080/api/v1/auth/refresh` | refreshToken 쿠키로 accessToken 재발급. 200 `{ accessToken, tokenType }` |
| `POST http://localhost:8080/api/v1/auth/logout` | refreshToken 쿠키 삭제. 204 |
| `POST http://localhost:8080/api/v1/consumers/oauth/{provider}` | 소비자 소셜 로그인(kakao·naver·google, `{ code, redirectUri, state }`). 기존 소비자 200 `{ accessToken, tokenType, consumer: { id, nickname, ageGroup, gender }, isNew: false, profileComplete: true }` + refreshToken 쿠키, 처음 온 소비자 200 `{ signupToken, isNew: true, profileComplete: false }` |
| `PUT http://localhost:8080/api/v1/consumers/me/profile` | 가입 완료(`Authorization: Bearer {signupToken}`, `{ nickname, ageGroup, gender }`, `ageGroup`은 10대·20대·30대·40대·50대+, `gender`는 여·남). 200 `{ id, nickname, ageGroup, gender, profileComplete: true, accessToken, tokenType }` + refreshToken 쿠키 |
| `GET http://localhost:8080/api/v1/consumers/me` | 내 계정(소비자). 200 `{ id, nickname, ageGroup, gender, profileComplete: true }` |
| `POST http://localhost:8080/api/v1/product-drafts` | 등록 건 생성(기업, `{ entryPath: analysis\|direct }`). 201 `{ id, entryPath, status, latestProductRevisionId, productId, createdAt }` |
| `GET http://localhost:8080/api/v1/product-drafts?cursor=&size=&status=` | 자사 등록 건 목록(기업). 200 `{ items: [{ id, entryPath, status, name, price, productId, updatedAt }], nextCursor }`. size 기본 20·최대 100 |
| `GET http://localhost:8080/api/v1/product-drafts/{productDraftId}` | 자사 등록 건 상세(기업). 200 `{ id, entryPath, status, productId, latestRevision, latestProductCheck, reviews, updatedAt }`. `latestRevision`은 `{ id, revisionNo, name, categoryId, price, totalAmount, amountUnit, unitLabel, keyFeatures, keywords, description, mainProductImageId, createdAt }`이고, `totalAmount`는 뒤쪽 0·지수 표기 없는 JSON 숫자(600.00 → `600`), V8 전 수정본은 `totalAmount`·`amountUnit`이 `null`(ROC-180) |
| `POST http://localhost:8080/api/v1/product-drafts/{productDraftId}/revisions` | 수정본 저장(기업, 저장할 때마다 새 행, `{ name, categoryId, price, totalAmount, unitLabel, keyFeatures, keywords, description, mainProductImageId }`). 핵심 특징 `keyFeatures`·상품 상세 설명 `description` 필수(앞뒤 공백 제거, 공백뿐이면 누락, 길이 상한 없음), 빠진 항목은 모두 400 `REQUIRED_FIELD_MISSING`(`details.fields`, 순서 name·categoryId·price·totalAmount·unitLabel·keyFeatures·description·mainProductImageId). `companyDescription`은 없앰(보내면 무시, ROC-172). 전체 중량 `totalAmount`(JSON 숫자, 필수, 묶음은 합계)는 0보다 크고 소수 둘째 자리까지·99999999.99 이하가 아니면 400 `INVALID_INPUT`(field `totalAmount`, 가격 정수 검사와 같은 단계). 단위 `amountUnit`은 받지 않고(보내면 무시) 고른 세부 카테고리의 `amountUnit`을 복사해 저장(ROC-180). 201 `{ id, revisionNo, productCheck: { result, hits, checkedAt }, createdAt }`. 저장 때마다 문구 검사(아래 「문구 검사」). 금지어가 있어도 저장은 201(`result: "fail"`). 승인된 등록 건(상품을 내린 것 포함)이면 409 `PRODUCT_LISTED`(확인 순서 404 → 403 → 409 → 입력 검증). 심사 대기(pending) 중 저장은 허용 |
| `POST http://localhost:8080/api/v1/product-drafts/{productDraftId}/submit` | 진열 요청(기업, 헤더 `Idempotency-Key` 필수). 201 `{ productReviewId, productDraftId, status: "pending", message }`. 필수 정보(전체 중량 포함, V8 전 수정본은 다시 저장해야 함)·대표 이미지가 없으면 400 `REQUIRED_FIELD_MISSING`, 최신 수정본의 최신 문구 검사가 pass가 아니면 400 `CONTENT_CHECK_FAILED`(`details.hits`). 승인된 등록 건이면 409 `PRODUCT_LISTED`(재심사 없음, 같은 키 재요청은 처음 응답 재생). 반려된 등록 건은 반려된 심사의 대상 수정본 이후에 저장한 수정본이 최신이면(심사 대기 중 저장 포함) 새 키로 다시 요청할 수 있음(아니면 409 `CONFLICT`) |
| `GET http://localhost:8080/api/v1/operator/product-reviews?status=&companyId=&cursor=&size=` | 운영자 심사 목록(운영자). 200 `{ items: [{ id, company: { id, name }, productName, status, submittedAt }], nextCursor }`. size 기본 20·최대 100 |
| `GET http://localhost:8080/api/v1/operator/product-reviews/counts` | 운영자 심사 상태별 건수(운영자). 200 `{ pending, approved, rejected }`. 목록과 같은 기준(`productReview.status`)으로 세고 없는 상태도 0. 쿼리 파라미터 없음. 토큰 없음 401 `UNAUTHORIZED`, 소비자·기업 403 `FORBIDDEN` |
| `GET http://localhost:8080/api/v1/operator/product-reviews/{productReviewId}` | 운영자 심사 상세(운영자). 200 `{ id, status, submittedAt, reviewedAt, reason, company, productDraftId, revision, mainProductImage: { id, mimeType, byteSize, url }, latestProductCheck, history }`. `revision`은 등록 건 상세 `latestRevision`과 같은 13개 필드(`totalAmount`·`amountUnit` 포함, ROC-180). `mainProductImage.url`은 업로드 응답 `url`과 같은 규칙(`rocket.storage.public-base-url` + "/" + storageKey) |
| `POST http://localhost:8080/api/v1/operator/product-reviews/{productReviewId}/approve` | 승인(운영자). 진열 상품을 만든다(심사 대상 수정본의 `totalAmount`·`amountUnit`도 옮김, ROC-180). 200 `{ productReviewId, status, productDraftStatus, productId, listedAt }` |
| `POST http://localhost:8080/api/v1/operator/product-reviews/{productReviewId}/reject` | 반려(운영자, `{ reason }`). 200 `{ productReviewId, status: "rejected", productDraftStatus: "rejected" }`. 사유는 앞뒤 공백을 지워 저장하고 기업 등록 건 상세 `reviews[].reason`에 그대로 보임. 사유 없음·공백뿐 400 `REASON_REQUIRED`, 500자 초과 400 `INVALID_INPUT`(`fields` reason), 없는 심사 404 `NOT_FOUND`, 이미 처리된 심사 409 `REVIEW_ALREADY_DECIDED` |
| `POST http://localhost:8080/api/v1/product-images` | 대표 이미지 업로드(기업, `multipart/form-data` 파트 `file` 1개). 201 `{ id, imageType: upload, mimeType, byteSize, url, createdAt }`. JPG·PNG·WebP(내용·최소 구조로 판정), 최대 5MB |
| `POST http://localhost:8080/api/v1/idea-analyses` | 1차 아이디어 분석 접수(기업, ROC-195, ai#72, `{ oneLiner }`). 202 `{ jobId, type: "idea_analysis", status, statusUrl: "/api/v1/ai-jobs/{jobId}" }`(`jobId`는 AI가 준 값). 한 줄 소개 없음·공백뿐(본문 없음 포함) 400 `ONE_LINER_REQUIRED`, 앞뒤 공백을 지운 뒤 200자 초과 400 `INVALID_INPUT`(fields oneLiner). AI에는 지운 `oneLiner`와 네이버 분야 코드가 있는 세부 카테고리 전체 `categories[{ id, path: [대, 중, 소], naverCategoryCode }]`를 보냄(코드 있는 세부 카테고리가 없으면 AI를 부르지 않고 503 `AI_UNAVAILABLE`). 진행 중 작업만으로 보관소가 꽉 차면 503, AI의 400 `INVALID_INPUT`은 500 `INTERNAL_ERROR`, 그 밖의 AI 오류는 그대로 전달. 중복 요청 방지 없음. AI가 `WAITING`(1차 결과 대기)이 되면 **작업 조회가** 네이버 데이터랩 쇼핑인사이트·검색광고를 조회해 `naver-results`로 이어 가고(전용 스레드풀, 작업당 한 번, 네이버 실패는 항목별 `failed`), 그동안 브라우저에는 `RUNNING`으로 보임. 완료 `result`에는 AI 결과에 `oneLiner`와 `priceStats`(분류된 세부 카테고리의 가격 참고 통계, `GET /categories/{id}/price-stats`와 같은 모양, 없으면 `null`)를 붙임 (`docs/adr/2026-11-04-idea-analysis.md`) |
| `POST http://localhost:8080/api/v1/intro-drafts` | 상품 설명 초안 생성 접수(기업, ROC-196, `{ name, categoryId, price, unitLabel, keyFeatures, description?, keywords?, totalAmount? }`). 202 `{ jobId, type: "intro_draft", status, statusUrl: "/api/v1/ai-jobs/{jobId}" }`이고 `jobId`는 AI 서버가 준 값(인사이트와 같음). 결과는 `GET /ai-jobs/{jobId}`로 조회. 입력 검사는 수정본 저장과 같은 규칙·코드(`productdraft/service/ProductInputRules`): 필수 누락 400 `REQUIRED_FIELD_MISSING`(`details.fields`, 순서 name·categoryId·price·unitLabel·keyFeatures) → 정수·전체 중량 형식 400 `INVALID_INPUT` → 100원 미만 400 `INVALID_TEST_PRICE` → 키워드 10개 초과 400 `TOO_MANY_KEYWORDS` → 없는·세부 아닌 카테고리 400 `INVALID_INPUT`(fields categoryId). `companyDescription`은 받지 않음(보내면 무시, ADR-033). AI `POST /ai/v1/intro-drafts`에는 `{ name, categoryName, price, unitLabel, keyFeatures, description, keywords, totalAmount, amountUnit }`(카테고리 ID 대신 세부 카테고리 이름, 중량이 있을 때만 카테고리 단위)를 보냄. 작업은 인사이트와 같은 서버 메모리 보관소(`ai/job/store`)에 둔다: 진행 중 작업만으로 꽉 차면 AI를 부르지 않고 503 `AI_UNAVAILABLE`, 경로에 쓸 수 없는 AI jobId나 이미 보관 중인 jobId도 503. AI 접수 오류(503 `AI_BUDGET_EXCEEDED`·`AI_UNAVAILABLE`, 504 `AI_TIMEOUT` 등)는 그대로 전달. 접수 응답부터 `FAILED`면 운영자 알림을 한 번 남김. 초안은 저장하지 않고 중복 요청도 막지 않음 (`docs/adr/2026-11-04-intro-draft.md`) |
| `POST http://localhost:8080/api/v1/product-image-generations` | 대표 이미지 생성 요청(기업, ROC-303, ai 저장소 ADR 2026-11-12 대표 이미지 생성, `{ generationGroupId, name, categoryId, keyFeatures, keywords? }`). 202 `{ jobId, type: "image_draft", status, statusUrl, attemptNo, remainingRetries }`이고 `jobId`는 AI 서버가 준 값(설명 초안과 같은 보관소). 결과는 `GET /ai-jobs/{jobId}`로 조회. 확인 순서(앞에서 걸린 하나만): 입력 400(설명 초안과 같은 규칙·코드 `REQUIRED_FIELD_MISSING`·`INVALID_INPUT`·`TOO_MANY_KEYWORDS`, `generationGroupId`가 uuid가 아니면 `INVALID_INPUT`, `categoryId`는 존재하는 depth 3) → 그룹 3회 소진 409 `IMAGE_GENERATION_LIMIT`(`details.maxAttempts: 3`) → 마지막 완료된 시도와 입력이 같음 409 `IMAGE_INPUT_UNCHANGED` → 기업 하루 상한 429 `IMAGE_GENERATION_DAILY_LIMIT`(`details.limit: 20`, failed·10분 지난 요청 포함 그날 요청 전체) → 같은 그룹에 10분 안의 진행 중 시도 409 `IMAGE_GENERATION_IN_PROGRESS` → 보관소 자리 없음 503 `AI_UNAVAILABLE`. 이후 AI 접수 오류는 그대로 전달하고 그때는 기록을 남기지 않음. AI `POST /ai/v1/image-drafts`에는 `{ name, categoryName(세부 카테고리 이름), midCategoryCode(중분류 네이버 코드), keyFeatures, keywords }`를 보냄(가격·용량·설명은 안 보냄). 상세는 「대표 이미지 생성」 절 |
| `GET http://localhost:8080/api/v1/categories` | 카테고리 목록(소비자·기업·운영자, ROC-173). 200 `{ items: [{ id, parentCategoryId, depth, name, isOpen, sortOrder, naverCategoryCode, amountUnit }] }`. `amountUnit`은 세부 카테고리의 전체 중량 단위 `g`·`ml`(아이스크림만 `ml`, ROC-180). 3단계(depth 1 대분류·2 중분류·3 소분류) 전체를 평평한 목록으로, `depth`·`sortOrder`·`id` 오름차순(부모가 자식보다 먼저). 페이지네이션 없음. `isOpen = false`도 포함(화면이 "준비 중" 표시), 대분류의 `parentCategoryId`와 코드가 없는 `naverCategoryCode`는 `null`, `name`은 저장값 그대로. 비어 있으면 `items: []`. 비회원 401 `UNAUTHORIZED` |
| `GET http://localhost:8080/api/v1/categories/{categoryId}/price-stats` | 세부 카테고리 가격 참고 통계(기업, ROC-123·124). 200 `{ categoryId, status, sampleCount, medianPrice, p25Price, p75Price, methodVersion, computedAt, amountUnit }`. 가격은 100g(ml)당 원 단위 정수(중앙값·25%·75% 분위수, 진열 중인 기존 상품 중 전체 중량이 있고 단위가 카테고리 단위와 같은 것). `status`는 표본 5개 이상 `ok`, 미만 `insufficient`(가격 세 개 `null`, `sampleCount`는 0 포함 채움). `amountUnit`은 `g`·`ml`. 조회할 때마다 계산해 최근 행과 비교: 행이 없거나 산식 버전·결과(상태·표본 수·네 가격·표본 상품 ID)가 다르면 새 행을 넣고, 같으면 최근 행(그 `computedAt`)을 줌. ASCII 10진 정수가 아니면 400 `INVALID_INPUT`(`details.fields` categoryId), 세부 카테고리가 아니면 400 `NOT_LEAF_CATEGORY`, 없는 카테고리 404 `NOT_FOUND`, 소비자·운영자 403 `FORBIDDEN`, 비회원 401 (`docs/adr/2026-11-03-category-price-stats.md`) |
| `GET http://localhost:8080/api/v1/products?categoryId=&keyword=&cursor=&size=` | 장보기 상품 목록(소비자·운영자). 200 `{ items: [{ id, productType, categoryId, name, price, unitLabel, imageUrl }], nextCursor }`. `status = listed`만, `listedAt`·`id` 내림차순, `size` 기본 20(1~100). `categoryId`는 하위 카테고리 상품 포함(없는 카테고리는 빈 목록), `keyword`는 상품명 또는 `keywords` 부분 일치(대소문자·띄어쓰기 무시, 앞뒤 공백 제거 뒤 50자 이하, 51자 이상 400 `INVALID_INPUT`(fields keyword), ROC-125). 같은 뜻의 낱말(동의어, `src/main/resources/search/synonyms.csv`)과 이름 낱말(`/`로 나눔)이 검색어와 같거나 검색어로 끝나는 세부 카테고리(depth 3)의 상품도 찾고(검색어 2자 이상, 기타·일반·식품 같은 일반어만으로는 제외, `categoryId`와는 AND), 진열 상품 전체에서 한 건도 없으면 자모 편집 거리로 가까운 낱말(동의어·세부 카테고리 이름·진열 상품명 낱말) 최대 3개를 차례로 써서 처음으로 결과가 있는 것으로 오타를 고쳐 다시 찾음(응답에 교정어 없음, ROC-284). `imageUrl` = `rocket.storage.public-base-url` + "/" + 대표 이미지 storageKey. 기업 토큰은 403 `FORBIDDEN` |
| `GET http://localhost:8080/api/v1/products/{productId}` | 장보기 상품 상세(소비자·운영자). 200 목록 항목 + `description`. 없거나 진열 중이 아니면 404 `PRODUCT_NOT_FOUND` |
| `GET http://localhost:8080/api/v1/company/products?cursor=&size=` | 자사 상품 목록(기업, ROC-194). 200 `{ items: [{ id, name, price, status, listedAt, productDraftId, hiddenAt, categoryPath, mainImageUrl }], nextCursor }`. 토큰의 기업의 상품만(진열 중 `listed`·내림 `hidden`이 한 목록에 섞임, 다른 기업 상품·기업과 연결되지 않은 기존 상품·승인 전 등록 건은 없음), `listedAt`·`id` 내림차순, `size` 기본 20(1~100), 마지막 페이지의 `nextCursor`는 `null`, 상태 필터 없음. `hiddenAt`은 내린 상품만 값이 있고 진열 중이면 `null`, `categoryPath`는 대분류 > 중분류 > 소분류 이름을 `" > "`로 이은 값(상품이 상위 단계에 붙어 있으면 있는 단계까지만), `mainImageUrl` = `rocket.storage.public-base-url` + "/" + 대표 이미지 storageKey. 전체 중량은 싣지 않음. 확인 순서 기업 아님 403 `FORBIDDEN`·토큰 없음 401 `UNAUTHORIZED` → 기업 계정 없음 401 → 정지 기업 403 `ACCOUNT_SUSPENDED` → 틀린 `cursor`·`size` 400 `INVALID_INPUT`(`details.fields`에 모두). 내리기 응답과 달리 `hiddenAt`·`categoryPath`·`mainImageUrl`이 더해짐 (`docs/adr/2026-11-04-company-product-list.md`) |
| `PATCH http://localhost:8080/api/v1/company/products/{productId}` | 자사 상품 내리기(기업, `{ "status": "hidden" }`, 승인 없음). 200 `{ id, name, price, status: "hidden", listedAt, productDraftId }`. 이미 내린 상품도 200(바꾸지 않음). 그 상품이 후보인 진행 중 월드컵(다른 기업 것 포함)도 같은 트랜잭션에서 내려가고(`closed`·`closedAt`, ROC-299, 응답은 그대로, 이미 내린 상품을 다시 내려도 남은 열린 월드컵은 닫음). 확인 순서 기업 아님 403 `FORBIDDEN` → 없는 상품 404 `PRODUCT_NOT_FOUND` → 다른 기업·기업과 연결되지 않은 기존 상품 403 `FORBIDDEN_COMPANY` → `status`가 `hidden`이 아니거나 없음·본문 없음 400 `INVALID_STATUS`(다시 진열 `listed`도 400). 본문이 JSON이 아니면 400 `INVALID_INPUT`. 본문이 있는데 `Content-Type`이 없거나 `text/plain` 등이면 컨트롤러 전에 415 `UNSUPPORTED_MEDIA_TYPE`(404·403보다 먼저) |
| `GET http://localhost:8080/api/v1/company/world-cup-candidates?type=&categoryId=&keyword=&cursor=&size=` | 월드컵 후보로 고를 상품 목록(기업, ROC-287, 공통 ADR-070 제안). 200 `{ items: [{ id, name, price, unitLabel, imageUrl, productType, categoryId }], nextCursor }`(`categoryId`는 상품이 달린 카테고리 id, ROC-312). `type`은 필수이고 `upcoming`(토큰의 기업의 진열 중 테스트 상품) 또는 `existing`(진열 중 기존 상품, 회사 제한 없음, 카테고리는 `categoryId`로 선택)만 받음. 다른 기업의 테스트 상품·내린 상품은 나오지 않음. `categoryId`는 선택(ROC-312)이고 장보기 `GET /products`의 `categoryId`와 같은 규칙: 그 카테고리와 모든 하위 카테고리의 상품만, 빈 문자열은 생략과 같음, int 범위 정수가 아니면 400 `INVALID_INPUT`, 형식이 맞는데 없는 카테고리면 400이 아니라 빈 목록 200, `type`·`keyword`와 AND(필터를 바꾸면 `cursor` 없이 처음부터 조회). `keyword`는 상품명 부분 일치(대소문자·띄어쓰기 무시, 장보기 검색의 정규화 재사용, 동의어·오타 교정 없음, 50자·NUL 거부). `listedAt`·`id` 내림차순, `size` 기본 20(1~100), 마지막 페이지의 `nextCursor`는 `null`. 확인 순서 기업 아님 403 `FORBIDDEN`·토큰 없음 401 → 기업 계정 없음 401 → 정지 기업 403 `ACCOUNT_SUSPENDED` → 틀린 `type`·`categoryId`·`keyword`·`cursor`·`size` 400 `INVALID_INPUT`(`details.fields`에 모두) (`docs/adr/2026-11-12-company-world-cup-api.md`) |
| `POST http://localhost:8080/api/v1/company/world-cups` | 기업 월드컵 등록(기업, 헤더 `Idempotency-Key` 필수, `{ title, description?, productIds }`, ROC-287). 201 `{ id, title, description, status: "open", createdAt, closedAt: null, completedCount: 0 }`(`description`은 없으면 `null`). 주최는 토큰의 기업, 후보 8행을 같은 트랜잭션에서 저장. `title`은 앞뒤 공백을 지운 1~30자, `description`은 지운 뒤 0~40자(비면 `null` 저장), 길이는 코드 포인트 수. 같은 키·같은 요청(제목·설명 공백, 후보 순서·uuid 대소문자 무시)은 월드컵을 새로 만들지 않고 처음 201 본문을 재생(그 사이 닫혔어도 처음 모양), 같은 키·다른 요청 409 `CONFLICT`. 확인 순서 기업 아님 403·토큰 없음 401 → 기업 계정 없음 401 → 정지 기업 403 `ACCOUNT_SUSPENDED` → 헤더 없음·형식 오류 400 `INVALID_INPUT`(fields `Idempotency-Key`) → 같은 키 재생·409 → 제목·설명·`productIds` 형식 오류 400 `INVALID_INPUT`(`details.fields`에 모두) → `productIds` 원소 수가 8이 아님 400 `WORLD_CUP_CANDIDATE_COUNT`(`details` `{ required, actual }`) → 후보 규칙 위반 400 `INVALID_WORLD_CUP_CANDIDATE`(`details.reason`: 중복 `DUPLICATE_PRODUCT` → 없거나 진열 중이 아니거나 다른 기업의 테스트 상품 `PRODUCT_NOT_AVAILABLE`(`details.productIds`, 서로 구분하지 않음) → 자사 테스트 상품 0개 `NO_OWN_TEST_PRODUCT`). 오류면 아무것도 저장하지 않고 멱등 기록도 남지 않음 |
| `GET http://localhost:8080/api/v1/company/world-cups?cursor=&size=` | 내 월드컵 목록(기업, ROC-287). 200 `{ items: [등록 응답과 같은 모양 { id, title, description, status, createdAt, closedAt, completedCount }], nextCursor }`. 토큰의 기업의 월드컵만(진행 중 `open`·닫힘 `closed` 모두, 다른 기업 월드컵은 없음), `createdAt`·`id` 내림차순, `size` 기본 20(1~100). `completedCount`는 그 월드컵의 우승 결과 행 수(같은 소비자의 여러 번도 각각). 정지 기업 403 `ACCOUNT_SUSPENDED`, 틀린 `cursor`·`size` 400 `INVALID_INPUT`(`details.fields`에 모두) |
| `POST http://localhost:8080/api/v1/company/world-cups/{worldCupId}/close` | 월드컵 내리기(기업, 본문 없음, ROC-287). 200 등록 응답과 같은 모양(`status: "closed"`, `closedAt`). 진행 중이면 `status`·`closedAt`을 함께 조건부 UPDATE(`where status = 'open'`)로 바꿔 이미 닫힌 월드컵의 `closedAt`을 덮어쓰지 않음, 이미 닫혔으면 바꾸지 않고 200. 후보·우승 결과는 그대로. 확인 순서 기업 아님 403·토큰 없음 401(정지 기업은 확인하지 않아 정지 기업도 내릴 수 있음) → 형식 틀린 ID 400 `INVALID_INPUT`(fields `worldCupId`) → 없는 월드컵 404 `WORLD_CUP_NOT_FOUND` → 다른 기업 월드컵 403 `FORBIDDEN_COMPANY`(월드컵 내용 없음) |
| `GET http://localhost:8080/api/v1/company/world-cups/{worldCupId}/ranking` | 자사 월드컵 우승 랭킹(기업, ROC-290). 200 소비자 랭킹과 같은 모양·같은 값(`{ completedCount, items: [{ rank, product: { id, name, imageUrl }, winCount, winRate }] }`, 후보 8개·정렬·`rank`·`winRate` 규칙 동일). 진행 중·닫힌 월드컵 모두 200. 확인 순서 기업 아님 403 `FORBIDDEN`·토큰 없음 401 → 기업 계정 없음 401 → **정지 기업 403 `ACCOUNT_SUSPENDED`**(조회 API 선례, 형식 확인보다 먼저) → 형식 틀린 ID 400 `INVALID_INPUT`(fields `worldCupId`) → 없는 월드컵 404 `WORLD_CUP_NOT_FOUND` → 다른 기업 월드컵 403 `FORBIDDEN_COMPANY`(랭킹 내용 없음, 소유를 확인한 뒤에야 읽음) (`docs/adr/2026-11-12-world-cup-ranking-api.md`) |
| `GET http://localhost:8080/api/v1/world-cups?cursor=&size=` | 참여할 수 있는 월드컵 목록(소비자 전용, ROC-288, 공통 ADR-070 제안). 200 `{ items: [{ id, title, description, roundSize, coverProducts: [{ id, name, imageUrl }] }], nextCursor }`. 진행 중(`open`)인 월드컵만(여러 기업의 월드컵이 함께, 닫힌 월드컵·없으면 빈 배열), `roundSize`는 항상 8, `description`은 없으면 `null`. 주최자(organizer)·기업·상품 유형은 없음(BR-003). **`coverProducts`(ROC-323)는 그 월드컵 후보 중 고정된 2개**(저장하지 않고 월드컵 id로 계산: `md5(월드컵 id 문자열 || 상품 id 문자열)` 오름차순 앞 2개, 같으면 상품 id 순, 배열 순서도 그 순서로 고정이라 왼쪽·오른쪽이 매번 같음, 같은 월드컵은 항상 같은 2개이고 월드컵마다 조합이 다를 수 있음, 기존 월드컵에도 그대로 적용, 마이그레이션 없음). 이름·대표 이미지 주소(`imageUrl`, 장보기와 같은 규칙)만 있고 가격·회사명·브랜드·상품 유형은 없음(BR-003). 후보가 2개 미만이면 있는 만큼만(정상 데이터는 항상 8개). 쿼리는 페이지의 월드컵 수와 무관한 2개(목록 + 대표 상품 한 번에, N+1 없음). 대진 조회·기업 목록에는 없음. `createdAt`·`id` 내림차순, `size` 기본 20(1~100), 마지막 페이지의 `nextCursor`는 `null`, 틀린 `cursor`·`size` 400 `INVALID_INPUT`(`details.fields`에 모두). 기업·운영자 403 `CONSUMER_ONLY`·토큰 없음 401 (`docs/adr/2026-11-12-consumer-world-cup-api.md`) |
| `GET http://localhost:8080/api/v1/world-cups/{worldCupId}` | 월드컵 대진 조회(소비자 전용, ROC-288). 200 `{ id, title, description, roundSize, candidates: [{ id, name, price, unitLabel, imageUrl }] }`. 후보 8개를 **조회할 때마다 서버가 무작위로 섞은 순서**로 줌(앞의 두 후보가 첫 경기, 화면은 처음 받은 순서를 한 판 동안 유지). 브랜드·회사명·상품 유형은 없음(BR-003). 후보 상품이 내려가 있어도 8개를 그대로 보여 줌(ROC-299가 그런 월드컵을 닫음). 없는 월드컵과 닫힌 월드컵은 404 `WORLD_CUP_NOT_FOUND`(구분 없음), 형식 틀린 ID 400 `INVALID_INPUT`(fields `worldCupId`) |
| `POST http://localhost:8080/api/v1/world-cups/{worldCupId}/results` | 월드컵 우승 결과 저장(소비자 전용, `{ id, winnerProductId, occurredAt }`, ROC-289, 공통 ADR-026). 202 `{ saved: [id], duplicates: [] }`(새로 저장) 또는 `{ saved: [], duplicates: [id] }`(같은 `id`가 이미 있음: 내용을 비교하지 않고 다른 월드컵·소비자의 같은 id도 중복, 처음 행은 그대로). `consumerId`는 토큰, `ageGroup`·`gender`는 소비자 프로필, `receivedAt`은 DB 기본값이고 보내도 무시. `occurredAt`은 시간대 있는 ISO 8601(미래도 받음, 행동 이벤트와 같음). 확인 순서 기업·운영자 403 `CONSUMER_ONLY`·토큰 없음 401 → 소비자 없음 401·탈퇴 403 `ACCOUNT_WITHDRAWN` → 형식 400 `INVALID_INPUT`(`details.fields`에 `worldCupId`·`id`·`winnerProductId`·`occurredAt` 모두) → **같은 id 중복 202(월드컵이 지금 닫혔거나 없어도, 재시도 안전)** → 없는 월드컵 404 `WORLD_CUP_NOT_FOUND` → 닫힌 월드컵 409 `WORLD_CUP_CLOSED` → 이 월드컵의 후보가 아닌 우승 상품 400 `INVALID_INPUT`(fields `winnerProductId`). 같은 소비자가 같은 월드컵을 여러 번 마칠 수 있음(id가 다르면 각각 저장). `behaviorEvent`·`POST /events`는 바꾸지 않음(BR-012) |
| `GET http://localhost:8080/api/v1/world-cups/{worldCupId}/ranking` | 월드컵 우승 랭킹(소비자 전용, ROC-290, 공통 ADR-070 결정 12·13). 200 `{ completedCount, items: [{ rank, product: { id, name, imageUrl }, winCount, winRate }] }`. `completedCount`는 그 월드컵의 우승 결과 행 수(같은 소비자의 반복도 판마다 센다), `items`는 **후보 8개 모두**(우승 0회 포함)를 `winCount` 내림차순·같으면 상품 이름 오름차순(문자 코드 순, DB 언어 설정과 무관)·그다음 상품 id 순으로 줌. `rank`는 동점이어도 겹치지 않는 순번 1~8. `winRate`는 `winCount ÷ completedCount × 100`을 소수 첫째 자리 `HALF_UP`(예: 1/3 → 33.3, 1/8 → 12.5)로 서버가 계산한 JSON 숫자, `completedCount`가 0이면 모두 `0.0`. 집계는 후보 `left join` 우승 결과 `group by` SQL 한 번(N+1 없음). **닫힌 월드컵도 200**, 없는 월드컵 404 `WORLD_CUP_NOT_FOUND`, 형식 틀린 ID 400 `INVALID_INPUT`(fields `worldCupId`), 내려간 상품도 후보면 포함. 회사명·브랜드·상품 유형 없음(BR-003), 대시보드 지표·AI 인사이트 입력과 무관(BR-012). 기업·운영자 403 `CONSUMER_ONLY`·토큰 없음 401 (`docs/adr/2026-11-12-world-cup-ranking-api.md`) |
| `GET http://localhost:8080/api/v1/company/products/{productId}/metrics?from=&to=&unit=` | 자사 상품 핵심 지표, 일·주 추이, 고객군, 소표본, 서버 판정(기업, ROC-134·135·136·137·138). 200 `{ productId, range: { from, to, unit, timezone: "Asia/Seoul" }, collection: { listedAt, basis }, core: { views, purchases, uniqueViewers, uniqueBuyers, smallSample }, conversionRate, trend: [{ period, days, views, purchases, uniqueViewers, uniqueBuyers, conversionRate, smallSample }], segments: { ageGroup: [{ group, uniqueViewers, uniqueBuyers, rate, smallSample }], gender: [...], ageGroupGender: [...] }, proposed: { conversionInterval, previous, impression, pricePosition, categoryBaseline, sample, trendIntervals, segmentIntervals, segmentRatios, keyTargetGroups, keyTargetGap, judgements, priceSurvey } }`. 원천은 `behaviorEvent`(탈퇴 소비자 포함). `core`·`trend`·`segments`는 `product_view`·`virtual_purchase`만 센다(`cart_add`는 쓰지 않음). `impression`은 `proposed.impression`의 고유 노출자·노출 대비 조회율 분자에만 쓴다(ROC-138). `conversionRate` = 고유 구매자 ÷ 고유 조회자, 0~1, 소수 셋째 자리 HALF_UP(끝의 0 제거), 고유 조회자 0이면 `null`. `from`·`to`는 `YYYY-MM-DD`(Asia/Seoul, 양 끝 포함), 생략한 쪽은 운영 기간(진열일 ~ 오늘, 내린 상품은 내린 날 = `hiddenAt`의 KST 날짜, ROC-178)으로 채우고 운영 기간과 겹치는 부분만 세서 `range`에 그 기간을 돌려줌. 겹치지 않으면 200 core 0·`conversionRate` null(`range`는 요청 기간). `unit`은 day(기본)·week이고 `trend` 칸의 단위. `trend`는 날짜 오름차순, `period`는 일 단위 그 날짜·주 단위 그 주 월요일(기간이 주 중간에 시작해도 월요일), `days`는 그 칸에서 센 날 수(일 1, 주 1~7). 칸의 `views`·`purchases`는 칸 안 행 수(더하면 core와 같음), `uniqueBuyers`는 core와 뜻이 다른 "전환한 조회자"(칸의 고유 조회자 중 칸 안 첫 조회 시각 이상·+7일 미만에 구매, 설정 `rocket.dashboard.trend-conversion-window`). 데이터가 있으면 기간의 모든 날(주)을 0 칸(`conversionRate` null)으로 채우고, 기간 안 조회·구매가 0건이거나 운영 기간과 겹치지 않으면 `trend: []`. `segments`는 core와 같은 산식(기간 안 고유 조회자·고유 구매자, `rate` = 고유 구매자 ÷ 고유 조회자, 같은 반올림·0명이면 null)을 이벤트 행의 `ageGroup`·`gender`(기록 시점 값)별로 센 것이고, 칸은 연령대 5(10대·20대·30대·40대·50대+)·성별 2(여·남)·연령대×성별 10(연령대 우선, `30대·여`처럼 U+00B7) 고정 순서, 조회자 0인 칸도 포함. 데이터 없음·운영 기간과 겹치지 않으면 `segments: { ageGroup: [], gender: [], ageGroupGender: [] }`. 내린 상품도 조회. 확인 순서 토큰 없음 401 `UNAUTHORIZED`·기업 아님 403 `FORBIDDEN` → 형식이 틀린 productId 400 `INVALID_INPUT` → 없는 상품 404 `PRODUCT_NOT_FOUND` → 다른 기업·기존 상품 403 `FORBIDDEN_COMPANY` → 날짜 형식 오류·`from > to` 400 `INVALID_RANGE`(`details.fields`) → `unit` 오류 400 `INVALID_INPUT`. `smallSample`은 그 대상(core·추이 칸·고객군 칸)의 고유 조회자가 설정 `rocket.dashboard.small-sample-viewers`(기본 30) 미만이면 `true`(30명은 `false`, 조회 수는 보지 않음, 조회자 0명·데이터 없음의 core도 `true`). `proposed`(ROC-138, 공통 ADR-029·040 제안, 늘 객체)는 서버 판정이다: 전환율 윌슨 95% 구간(`conversionInterval`·`trendIntervals`(trend 칸마다)·`segmentIntervals`(연령대 5 + 성별 2), 0명이면 `null`), 표본 충분도 `sample`(30명 미만 판정 보류·30명 이상 100명 미만 예비·100명 이상 판정 가능, 설정 `rocket.dashboard.judgeable-viewers`), 핵심 타깃 후보 `keyTargetGroups`(조회자 30명 이상·전체 대비 1.2배 이상(설정 `rocket.dashboard.key-target-lift`)·하한 > 전체 전환율. 순서는 전환율(소수 셋째 자리로 보이는 값) 높은 순이고 같으면 연령대 → 성별 → 연령대×성별 순서, 축을 가리지 않음, ROC-212), 1·2위 차이 `keyTargetGap { first, second, diff(1위 − 2위 전환율, 0~1, 보이는 값끼리 뺀 값·다시 반올림하지 않음), code(`close` = 차이가 설정 `rocket.dashboard.key-target-close-gap`(0.01 = 1%p) 미만·동률 포함, `distinct` = 이상) }`(후보가 2개 미만이면 `null`, 키는 남음, ROC-212, 공통 ADR-058 제안), 전체 대비 배수 `segmentRatios [{ group, ratio }]`(연령대 5 → 성별 2 → 연령대×성별 10 = 17칸, `ratio` = 고객군 전환율 ÷ 전체 전환율을 정확한 분수 (고객군 구매자 × 전체 조회자) ÷ (고객군 조회자 × 전체 구매자)로 소수 둘째 자리 HALF_UP 한 번·끝 0 제거, 고객군 조회자 0명·전체 전환율 없음·0이면 `ratio` `null`, `segments`가 비면 빈 배열, 소표본 칸도 값은 싣는다, ROC-212), 직전 칸 `previous`(trend 끝에서 두 번째 칸. `conversionRate`·`uniqueBuyers`·`uniqueViewers`는 그 칸 값 그대로이고, `viewRate`는 그 칸의 실제 날짜 범위(기간 경계에 잘린 칸은 잘린 범위)로 센 노출 대비 조회율 = 칸 안에 노출과 조회가 모두 있는 소비자 ÷ 칸의 고유 노출자, 0~1·전환율과 같은 반올림, 칸의 고유 노출자 0명이면 `null`. 칸이 2개 미만이면 `previous` 자체가 `null`), 노출 `impression { uniqueImpressed(고유 노출자 = 기간 안 그 상품의 impression이 있는 서로 다른 소비자 수), viewRate(노출과 조회가 모두 있는 소비자 수 ÷ 고유 노출자, 항상 0~1, 전환율과 같은 반올림) }`(고유 노출자 0명이면 `impression` 자체가 `null`, 키는 남음; ai `docs/metrics/dashboard-metrics.md` 2.4절, ROC-157), 가격 위치 `pricePosition { diffRate((테스트 상품 100g(ml)당 가격 − medianPrice) ÷ medianPrice, 0~1·음수 가능), medianPrice, p25Price, p75Price(ROC-123 통계, 저장하지 않는 계산), unitPrice(테스트 상품 100g(ml)당 원), amountUnit }`(조회 기간과 무관, 중량 없음·세부 카테고리 아님·단위 다름·표본 5개 미만이면 `null`), 카테고리 비교 `categoryBaseline { categoryName, conversionRate(같은 세부 카테고리 기존 상품 평균 = Σ상품별 고유 구매자 ÷ Σ상품별 고유 조회자, 0~1·전환율과 같은 반올림, 조회자 0이면 null), conversionInterval(그 평균의 윌슨 95% 구간 { lower, upper }, 같은 합으로 계산·표시 전용, 조회자 0이면 null, ROC-205), uniqueViewers(기존 상품 Σ고유 조회자), smallSample(30명 미만), ratio(이 상품 전환율 ÷ 기존 평균, 소수 둘째 자리 HALF_UP, 없으면 null), judgement { code(higher·similar·lower·insufficient), tone, label }, testProducts { conversionRate, conversionInterval, uniqueViewers, smallSample } | null(조회자가 있는 다른 기업 테스트 상품이 2곳 미만이면 null, 보여 주기만 하고 판정에 쓰지 않음) }`(ROC-199, 공통 ADR-049·029 제안. 비교 상품은 같은 `product.categoryId`의 계산 시점 `listed` 상품: 기존 상품과 요청 기업이 아닌 기업의 테스트 상품. 세부 카테고리가 아니거나 카테고리가 없거나 고른 기간이 운영 기간과 겹치지 않으면 `categoryBaseline`이 `null`, 판정은 상품 윌슨 구간 하한 > 기존 평균 높음·상한 < 기존 평균 낮음·그 밖 비슷함, 상품 또는 기존 평균 조회자가 30명 미만이면 판정 보류, 최상위 `comparison`은 없음), 판정 카드 `judgements`(sample·category·trend·target·price 5장, `judgement { code, tone, label }`·`basis`, 문구는 임시, `basis`에는 응답 값·설정 기준값만 쓰고 날짜는 `YYYY-MM-DD`, ai PR #67 6절. 핵심 타깃 카드는 후보가 2개 이상이면 끝에 1·2위 차이 결과와 기준을 붙인다(`… 상위 두 후보의 전환율 차이가 기준 1%p 미만이라 근소합니다.` / `… 기준 1%p 이상이라 차이가 있습니다.`, ROC-212). `price`는 category가 `lower`이고 `pricePosition.diffRate`(반올림 전)가 설정 `rocket.dashboard.price-check-diff-rate`(0.15) 이상이면 `check_price`, category가 보류이거나 가격 위치가 없으면 `insufficient`, 그 밖 `no_signal`). 기간 추이 판정은 `unit`과 관계없이 주 칸 첫 주·마지막 주의 95% 구간으로 한다. 조회 없는 구매 비율이 설정 `rocket.dashboard.collection-check-ratio`(0.1)를 넘으면 응답이 아니라 서버 WARN 로그만 남긴다(상품 ID·기간·비율·건수). 가격 평가 분포 `priceSurvey { responses, expensiveCount, fairCount, cheapCount, expensiveRate, fairRate, cheapRate, smallSample }`(ROC-317, FR-039, `docs/adr/2026-11-12-price-survey.md`, 늘 객체, `proposed` 끝): 소비자가 주문 카드에서 남긴 이 상품의 가격 평가(ROC-314 `priceRating`)를 센다. 기간 기준은 평가 제출 시각이 아니라 **주문 시각**(`virtualOrder.createdAt`, 고른 기간 = 운영 기간과 겹친 부분의 `from ≤ 주문 시각 < to`)이고 응답 단위는 평가 행 수(주문 품목 단위, 고유 소비자로 줄이지 않음)다. `responses` = 세 수의 합(long), 각 `Rate` = 답별 수 ÷ `responses`(0~1, `conversionRate`와 같은 반올림, 응답 0건이면 `null`), `smallSample` = `responses`가 설정 `rocket.dashboard.small-sample-price-ratings`(기본 30, 1보다 작으면 기동 실패) 미만(정확히 30건은 `false`, 0건은 `true`, 고유 조회자 기준과 별개). 응답이 없거나 이벤트가 없거나 운영 기간과 겹치지 않아도 같은 모양(수 0·비율 `null`·`smallSample` `true`)이고, 평가 SQL은 겹칠 때만 한 번 부른다. 응답률·가격 인식 지수·카테고리 비교 값은 없고 판정 카드·AI 입력에도 넣지 않는다 |
| `POST http://localhost:8080/api/v1/company/products/{productId}/insights` | AI 인사이트 접수(기업, ROC-186, 본문 `{ from?, to? }`, `YYYY-MM-DD`·Asia/Seoul·양 끝 포함, 대시보드와 같은 규칙으로 생략하면 운영 기간·본문 없어도 됨). 202 `{ jobId, type: "insight", status, statusUrl: "/api/v1/ai-jobs/{jobId}" }`(새로 접수하면 `CREATED`). AI에는 `{ productId, from, to, unit: "week", input }`을 보내고(`input`은 같은 상품·기간의 대시보드 계산 결과로 만든 AI 입력, ROC-187) `jobId`는 AI가 준 값 그대로. 같은 기업·상품·기간의 `CREATED`·`RUNNING` 작업이 있으면 AI를 부르지 않고 그 작업의 `jobId`를 202로 줌(끝난 작업은 새 작업). 확인 순서 기업 아님 403 `FORBIDDEN` → 없는 상품 404 `PRODUCT_NOT_FOUND` → 다른 기업·기존 상품 403 `FORBIDDEN_COMPANY` → 날짜 형식 오류·`from > to` 400 `INVALID_RANGE` → 고른 기간(운영 기간과 겹치는 부분)의 고유 조회자 0명 422 `NO_DATA`(대시보드 계산 결과로 판단, 소표본은 접수) → 중복 → AI. AI 오류는 그대로 전달(503 `AI_BUDGET_EXCEEDED` 등), 400 `INVALID_INPUT`만 500 `INTERNAL_ERROR`(AI 원문은 서버 ERROR 로그에만), 진행 중 작업만으로 보관소가 꽉 차면 503 `AI_UNAVAILABLE`. 접수가 실패하면 작업을 남기지 않음 같은 날 결과를 다시 쓴 202 `COMPLETED`에는 새로 만들 수 있는 시각 `regenerableAt`(다음 KST 자정, ISO UTC)을 더 줌(ROC-221). 이 응답에는 `result`가 없으므로 화면은 2초를 기다리지 않고 바로 작업 조회를 한 번 함. |
| `GET http://localhost:8080/api/v1/company/products/{productId}/insights?from=&to=` | 저장된 인사이트 생성 기록 목록(기업, ROC-230). 기간은 접수와 같은 규칙으로 정규화(생략하면 운영 기간)하고 정규화한 `from`·`to`와 같은 기간의 완료 리포트만 최신순으로 줌. 200 `{ from, to, items: [{ id, generatedAt, traceId? }], canCreateToday, regenerableAt? }`. `id`는 상세 조회에 쓰는 기록 ID, `generatedAt`은 작업 조회의 `generatedAt`과 같음. 오늘(KST, 접수일) 이 기간으로 만든 리포트가 있으면 `canCreateToday: false`와 다음 KST 자정 `regenerableAt`, 없으면 `true`이고 `regenerableAt` 키 없음. 기록이 없으면 빈 배열, 실패한 생성은 없음, 페이지네이션 없음. 권한·확인 순서는 접수와 같음(403 `FORBIDDEN` → 404 `PRODUCT_NOT_FOUND` → 403 `FORBIDDEN_COMPANY` → 400 `INVALID_RANGE`), 조회자 0명이어도 `NO_DATA` 아님. AI를 부르지 않음 (`docs/adr/2026-11-09-insight-history.md`) |
| `GET http://localhost:8080/api/v1/company/products/{productId}/insights/{insightId}` | 저장된 리포트 하나(기업, ROC-230). 200 본문은 저장된 결과 JSON 그대로(작업 조회 `result`와 같은 모양). 그 상품·기업의 기록이 아니거나 없으면 404 `NOT_FOUND`, `insightId` 형식 오류 400 `INVALID_INPUT`, 그 밖의 권한은 목록과 같음 |
| `GET http://localhost:8080/api/v1/ai-jobs/{jobId}` | AI 작업 조회(기업, ROC-186, 인사이트·설명 초안(ROC-196)·1차 분석(ROC-195) 공통). AI의 `WAITING`(1차 분석이 네이버 결과를 기다림)은 진행 중으로 보고 `RUNNING`으로 보이며 `result`를 싣지 않음. 200 `{ jobId, type, status, traceId?, createdAt, result?, error? }`(값이 없는 필드는 키를 뺌). 저장된 작업이 `CREATED`·`RUNNING`일 때만 AI에 물어 갱신하고(조회할 때만 갱신, 스케줄러 없음), `COMPLETED`·`FAILED`는 서버 메모리 값을 줌. `result`는 AI가 준 JSON 그대로(단 `image_draft`는 이미지를 저장하고 결과를 변환해서 줌, 「대표 이미지 생성」 절), `error`는 `{ code, message, details }`(실패한 인사이트만 사용자용 코드·고정 문구, 아래 「AI 인사이트 실패 오류 코드」, ROC-213. 설명 초안·1차 분석은 AI가 준 값 그대로). 작업을 만든 기업만(다른 기업 403 `FORBIDDEN_COMPANY`, 결과 없음), 없거나 보관 기간(접수 24시간)이 지났거나 서버 재시작으로 사라졌으면 404 `JOB_NOT_FOUND`. AI 조회가 실패하면 그 오류를 전달하고 작업은 그대로 둠(AI의 404 `JOB_NOT_FOUND`만 메모리 작업도 지우고 404). `FAILED`를 처음 본 순간 작업당 한 번 ERROR 로그로 운영자 알림 완료한 인사이트는 생성 시각 `generatedAt`(backend가 완료를 처음 본 시각)과 새로 만들 수 있는 시각 `regenerableAt`(접수일 다음 KST 자정)을 최상위에 더 줌. 다른 종류·진행 중·실패 작업은 두 키가 없음(ROC-221, `docs/adr/2026-11-06-insight-generation-times.md`). 완료한 인사이트가 DB에 저장됐으면 기록 ID `insightId`도 최상위에 더 줌(생성 기록 상세·목록 `id`와 같음, 저장 전·실패면 키 없음, ROC-230). 대표 이미지 생성(`image_draft`, ROC-303)은 AI가 `COMPLETED`를 처음 줄 때 이미지를 저장하고 결과를 `{ image: { id, url, mimeType }, style, check, attemptNo, remainingRetries }`로 바꿔 주며(base64는 응답·보관소에 남지 않음), 저장에 실패하면 `FAILED` `UPLOAD_FAILED`, AI의 `FAILED`(`IMAGE_GENERATION_FAILED`·`RESULT_EXPIRED`)는 그대로 전달. 「대표 이미지 생성」 절 참고. |
| `POST http://localhost:8080/api/v1/virtual-orders` | 가상 주문(소비자, 헤더 `Idempotency-Key` 필수, `{ purchasePath: cart\|direct, items: [{ productId, quantity }], payLabel }`, ROC-112·117·126). 201 `{ id, orderNo, purchasePath, totalAmount, payLabel, items: [{ productId, productName, presentedPrice, quantity, imageUrl, productStatus, productType, priceRating }], createdAt }`. `imageUrl`(지금 대표 이미지 주소, 없으면 `null`)·`productStatus`(지금 진열 상태 `listed`·`hidden`)는 주문 당시가 아니라 지금 상품 값(ROC-309). `productType`(`existing`·`upcoming`)·`priceRating`(내 가격 평가 `expensive`·`fair`·`cheap`, 평가 전 `null`이고 키는 남음)은 ROC-314로 더한 필드로 화면이 평가한 상품을 숨기는 데 쓴다(같은 키 재생 때 `priceRating`은 지금 값). 실제 결제 없음, 가격·합계는 서버가 진열 중인 상품 가격으로 계산하고 같은 트랜잭션에서 항목마다 `virtual_purchase` 이벤트 1건 기록. `items` 1~50개, 수량 1~99, `payLabel` 선택(50자 이하). 같은 키·같은 본문은 주문·이벤트를 새로 만들지 않고 처음 201 재생, 같은 키·다른 본문 409 `CONFLICT`. 확인 순서 기업·운영자 403 `CONSUMER_ONLY` → 토큰의 소비자 없음 401·탈퇴 403 `ACCOUNT_WITHDRAWN` → 헤더 없음·형식 오류 400 `INVALID_INPUT`(fields `Idempotency-Key`) → 같은 키 재생·409 → 본문 형식 오류 400 `INVALID_INPUT`(`details.fields`) → 수량 1~99 밖 400 `INVALID_QUANTITY` → 없거나 진열 중이 아닌 상품 400 `PRODUCT_NOT_LISTED`(`details.productIds`, 요청 순서). 오류면 아무것도 저장하지 않음 |
| `GET http://localhost:8080/api/v1/virtual-orders?cursor=&size=` | 내 가상 주문 목록(소비자, ROC-128). 200 `{ items: [POST 주문 응답과 같은 모양 { id, orderNo, purchasePath, totalAmount, payLabel, items: [{ productId, productName, presentedPrice, quantity, imageUrl, productStatus, productType, priceRating }], createdAt }], nextCursor }`. 본인 주문만, `createdAt`·`id` 내림차순, `size` 기본 20(1~100). 틀린 `cursor`·`size`는 400 `INVALID_INPUT`(`details.fields`에 모두). 항목은 주문 당시 스냅샷이고 요청 순서(`position`). 단 `imageUrl`·`productStatus`는 지금 상품 값이라 내린 상품도 이미지 주소를 주고 `hidden`(ROC-309). 품목에 `productType`·`priceRating`도 있다(ROC-314) |
| `GET http://localhost:8080/api/v1/virtual-orders/summary` | 내 가상 주문 누적 합계(소비자, ROC-338, 마이페이지 "지킨 돈", 공통 ADR-077 제안). 200 `{ totalAmount, orderCount }`(둘 다 JSON 정수, 감싸지 않음). `totalAmount`는 본인 `virtualOrder.totalAmount` 전체의 합(원, 0 이상, long), `orderCount`는 주문 수(주문 행 수, 품목 수가 아님)이고 기간 구분 없이 누적하며 취소 개념이 없어 모든 주문을 넣는다. 주문이 없으면 `0`, `0`. 집계 쿼리 한 번(`select coalesce(sum("totalAmount"), 0), count(*) from "virtualOrder" where "consumerId" = ?`), 품목을 읽지 않음. 사용자 식별은 토큰의 소비자 ID뿐(쿼리·경로의 ID 없음). 확인 순서 기업·운영자 403 `CONSUMER_ONLY` → 토큰 없음 401 → 토큰의 소비자 없음 401 `UNAUTHORIZED`·탈퇴 403 `ACCOUNT_WITHDRAWN`. 더 구체적인 리터럴 매핑이라 `/{virtualOrderId}`보다 우선해(선언 순서와 무관) 주문 ID 형식 오류(400)가 되지 않음 (`docs/adr/2026-11-14-virtual-order-summary.md`) |
| `GET http://localhost:8080/api/v1/virtual-orders/{virtualOrderId}` | 내 가상 주문 상세(소비자, ROC-128). 200 POST 주문 응답과 같은 모양. 확인 순서 기업·운영자 403 `CONSUMER_ONLY` → 토큰의 소비자 없음 401·탈퇴 403 `ACCOUNT_WITHDRAWN` → 형식 틀린 ID 400 `INVALID_INPUT` → 없는 주문 404 `ORDER_NOT_FOUND` → 다른 소비자의 주문 403 `FORBIDDEN_ORDER`(주문 내용 없음). 상품을 내리거나 이름·가격이 바뀌어도 주문 당시 값(`imageUrl`·`productStatus`만 지금 값, ROC-309. `priceRating`은 평가하면 값이 되고 `productType`과 함께 ROC-314) |
| `POST http://localhost:8080/api/v1/virtual-orders/{virtualOrderId}/price-ratings` | 가상 주문 품목의 가격 평가 저장(소비자, `{ productId, rating: expensive\|fair\|cheap }`, `Idempotency-Key` 받지 않음, ROC-314, 결정 기록 `docs/adr/2026-11-12-price-rating.md`, FR-028·SCR-012). 201 `{ virtualOrderId, productId, rating, createdAt }`, 새 표 `priceRating`(V17)에 저장하고 행동 이벤트는 기록하지 않음. 같은 주문·상품의 두 번째 제출은 값이 같든 다르든 409 `PRICE_RATING_ALREADY_SUBMITTED`(`details.rating` = 이미 저장된 값), 동시 제출도 하나만 저장. 확인 순서 기업·운영자 403 `CONSUMER_ONLY` → 토큰의 소비자 없음 401·탈퇴 403 `ACCOUNT_WITHDRAWN` → 입력 오류 400 `INVALID_INPUT`(경로 주문 ID 형식, 본문 `productId` 누락·형식, `rating` 누락·허용 값 밖, 틀린 항목을 모두 `details.fields`) → 없는 주문 404 `ORDER_NOT_FOUND` → 다른 소비자의 주문 403 `FORBIDDEN_ORDER` → 주문에 없는 상품 404 `ORDER_ITEM_NOT_FOUND` → 기존 상품(`productType` existing) 400 `PRICE_RATING_NOT_ALLOWED` → 409. 내려간(`hidden`) 상품도 주문 품목이면 평가할 수 있음 |
| `POST http://localhost:8080/api/v1/events` | 행동 이벤트 묶음 수집(소비자, `{ events: [{ id, eventType, productId, presentedPrice, occurredAt }] }`). `eventType`은 impression·product_view·cart_add만 받음. virtual_purchase는 가상 주문 API가 주문 저장과 같은 트랜잭션에서 기록하므로 여기서는 거절하고, `quantity`·`virtualOrderId`도 받지 않음(ADR-028). 202 `{ saved, duplicates }`: 이미 저장된 id와 같은 묶음에서 두 번째 이후로 나온 id는 내용을 비교하지 않고 duplicates(ADR-026). consumerId·ageGroup·gender·categoryId·receivedAt은 서버가 채우고 보내도 무시. 필수값·형식이 틀리거나(occurredAt은 시간대가 있는 ISO 8601, UTC 연도 0001~9999) virtual_purchase·없거나 내린(hidden) 상품이 있으면 400 `INVALID_EVENT`(`details.eventIds`, id를 읽을 수 없는 이벤트는 `details.eventIndexes`)로 묶음 전체를 저장하지 않음. 이미 저장된 id는 상품 확인보다 중복 판정이 먼저라, 내리기 전에 저장된 이벤트를 내린 뒤 다시 보내도 202 duplicates(상품을 확인하지 않고 행은 그대로). 새 id가 없거나 내린 상품을 가리킬 때만 400이고 `details.eventIds`에는 그 새 id만 담음(ADR-026 결정 1). UUID는 대문자도 받지만 응답의 `saved`·`duplicates`·`details.eventIds`에는 소문자 표준형으로 돌려줌. 탈퇴 소비자 403 `ACCOUNT_WITHDRAWN`, 토큰의 소비자 행이 없으면 401 `UNAUTHORIZED` |

상품 등록 건 API의 범위·검증 순서·목록 페이지네이션(임시)은 `docs/adr/2026-10-29-product-draft-api.md`에, 진열 요청·심사의 범위·확인 순서·상세 응답 모양은 `docs/adr/2026-10-29-product-review-submit-approve.md`에, 문구 검사 규칙은 `docs/adr/2026-10-29-content-check.md`에, 진열 중 수정·재심사 차단(`PRODUCT_LISTED`)은 `docs/adr/2026-10-29-listed-product-edit-lock.md`에, 장보기 상품 목록·상세의 노출 범위·필터·페이지네이션은 `docs/adr/2026-10-29-shopping-product-api.md`에, 검색 조건(categoryId 하위 카테고리 포함, keyword 상품명·keywords 검색과 50자 상한)은 `docs/adr/2026-11-02-shopping-search.md`에, keyword의 띄어쓰기·대소문자 무시·동의어·카테고리 이름 일치·오타 교정(ROC-284)은 `docs/adr/2026-11-11-shopping-search-synonyms-typo.md`에, 상품 내리기와 내린 상품의 공개 조회·이벤트·주문 차단은 `docs/adr/2026-11-02-product-hide.md`에, 자사 상품 목록의 필드·정렬·페이지네이션·정지 기업·`categoryPath`·인덱스 판단은 `docs/adr/2026-11-04-company-product-list.md`에, 이미 저장된 이벤트 id를 상품 확인보다 먼저 중복으로 보는 순서는 `docs/adr/2026-11-03-event-duplicate-before-product-check.md`에, 상품 지표의 범위·산식·기간·전환율 반올림·확인 순서는 `docs/adr/2026-11-02-dashboard-core-metrics.md`에, 일·주 추이의 산식(전환한 조회자, 7일)·`period`·`days`·빈 칸 규칙은 `docs/adr/2026-11-02-dashboard-trend.md`에, 고객군의 산식·이벤트 행 기준·칸과 순서·데이터 없음 모양은 `docs/adr/2026-11-02-dashboard-segments.md`에, 서버 판정 `proposed`(윌슨 구간·표본 단계·핵심 타깃·기간 추이·판정 카드·수집 점검 로그)와 임시 규칙은 `docs/adr/2026-11-03-dashboard-judgements.md`에, 카테고리 목록의 정렬·isOpen=false 포함·페이지네이션 없음은 `docs/adr/2026-11-03-category-list-api.md`에, 가상 주문의 저장·오류·orderNo는 `docs/adr/2026-10-29-virtual-order-api.md`에, 구매 이벤트 기록은 `docs/adr/2026-10-29-virtual-order-purchase-event.md`에, `items` 상한·합계 bigint는 `docs/adr/2026-10-30-virtual-order-limits.md`에, Idempotency-Key·같은 키 재생·검사 순서·`PRODUCT_NOT_LISTED` `details.productIds`는 `docs/adr/2026-11-02-virtual-order-idempotency.md`에, 주문 목록·상세 조회와 항목 순서는 `docs/adr/2026-11-02-virtual-order-lookup.md`에, 품목의 지금 대표 이미지 주소·진열 상태(`imageUrl`·`productStatus`)는 `docs/adr/2026-11-12-virtual-order-item-product.md`에 있습니다.

## 문구 검사 (금지어, ROC-129)

결정 기록: `docs/adr/2026-10-29-content-check.md`. 근거는 ADR-017·D-09, AIR-004, AC-06, BR-003.

수정본을 저장할 때마다 실제 브랜드명·상표를 금지어 목록으로 찾아 `productCheck` 행(`result` pass|fail, `hits`, `checkedAt`)을 같은 트랜잭션에 남기고 저장 응답 `productCheck`에 싣습니다. 금지어가 있어도 저장은 201이고, 진열 요청이 최신 수정본의 최신 검사가 pass가 아니면 400 `CONTENT_CHECK_FAILED`로 막습니다.

- 금지어 목록: `src/main/resources/content-check/banned-terms.txt`. 한 줄에 하나, `#`으로 시작하는 줄은 주석, 빈 줄 무시, UTF-8. **예시 목록이라 S-10 확정 전 팀 검토가 필요합니다.**
- 위치 설정: `rocket.content-check.banned-terms-location`(Spring 리소스 경로, 기본 `classpath:content-check/banned-terms.txt`). 배포 환경에서 jar 밖 파일을 쓰려면 `file:/경로`. 목록은 기동 때 한 번 읽으므로 바꾸면 다시 기동합니다.
- 파일이 없으면 기동하지 않습니다. 금지어가 하나도 없으면 모든 검사가 pass이고 기동 때 WARN 로그를 남깁니다.
- 테스트(`@SpringBootTest`)는 `src/test/resources/config/application.properties`로 테스트 전용 목록(`content-check/test-banned-terms.txt`: 신라면·농심·CJ)을 씁니다. 예시 목록이 바뀌어도 테스트가 깨지지 않게 하기 위해서입니다.

| 항목 | 규칙 |
|---|---|
| 검사 필드(정렬 순서) | `name` → `keyFeatures` → `description` → `keywords[0]`, `keywords[1]`, … → `unitLabel`(ROC-172. V7 전 검사 행의 hits에는 `companyDescription`이 남아 있을 수 있음) |
| 매칭 | 대소문자 무시, 문자열 안의 공백 문자(공백·탭·줄바꿈 등) 무시 부분 일치. "신 라 면"도 "신라면"에 걸림. 단 공백을 건너뛴 일치는 띄어 쓴 덩어리(토큰)를 통째로 덮을 때만 걸림("청정 원료"·"구워진 라면"은 안 걸림) |
| 짧은 영문 금지어 | 영문·숫자만으로 된 3자 이하(예: `CJ`)는 원문에서 바로 앞뒤가 영문·숫자가 아닐 때만. "CJ 제일"·"CJ제일"은 걸리고 "CJK"·"ABCJ"는 안 걸림 |
| hit | `{ text, field, start, end }`. 위치는 원문 문자열 기준 UTF-16 인덱스(end 제외), `text`는 원문에서 잘라 낸 부분(사이 공백 포함). 같은 위치 중복은 하나만, 필드 순서 다음 start·end 순 |
| 결과 | hit가 없으면 `pass`, 하나라도 있으면 `fail` |

진열 요청 확인 순서: 404 → 403 → 헤더 400 → 같은 키 재생 → 상태 409(승인 `PRODUCT_LISTED`·대기 `REVIEW_ALREADY_PENDING`·반려 `CONFLICT`) → `NO_REVISION` → `REQUIRED_FIELD_MISSING`(필수 텍스트 비었음·이미지 행 없음·다른 기업 이미지, 빠진 항목 모두 `details.fields`) → `CONTENT_CHECK_FAILED`(`details.hits` = 그 검사의 hits). 검사 행이 없는 최신 수정본(ROC-129 이전 저장)은 진열 요청 때 먼저 검사해 행을 따로 커밋하고 그 결과로 판단합니다. 실패한 진열 요청은 멱등 기록이 롤백되므로, 고친 수정본을 저장한 뒤 같은 키로 다시 보내면 다시 실행됩니다.

이미지 업로드의 형식·구조 판정·크기 설정·저장소(local·s3)·storageKey(`product-images/{imageId}.{jpg|png|webp}`, 공개 URL에 기업 ID를 넣지 않음)·실패 처리는 `docs/adr/2026-10-29-product-image-upload.md`에 있습니다. 로컬 기본 저장소는 `build/local-storage` 폴더에 쓰고(`./gradlew clean`으로 지워짐, 기동 때 WARN 로그), 저장한 이미지를 내려 주는 엔드포인트는 없습니다. S3 호출 시간 상한·재시도는 `rocket.storage.s3.api-call-timeout`(30s)·`api-call-attempt-timeout`(10s)·`max-retries`(2)입니다. 최대 크기(`rocket.product-image.max-bytes`)를 바꾸면 `spring.servlet.multipart.max-file-size`·`max-request-size`도 그보다 크게 함께 바꿉니다.

테스트:

```bash
./gradlew test
```

DB가 필요한 테스트(`@SpringBootTest`)는 Testcontainers로 `postgres:17` 컨테이너를 띄우므로 Docker가 실행 중이어야 합니다. compose DB가 아니라 테스트용으로 띄운 빈 컨테이너에 접속합니다. `@WebMvcTest`는 DB 없이 돕니다.

## 진열 상품 공개 규칙 (공개 상품 API 담당, ROC-111)

- 테스트 상품의 진열 상품(`product`) 행은 운영자 승인 때만 생깁니다. 승인 전 등록 건에는 행이 없습니다(BR-002, AC-07).
- 공개 상품 API(`GET /products`, `GET /products/{id}`)는 `product.status = 'listed'`인 상품만 돌려주고, 소비자 응답에 `companyId`·회사명을 넣지 않습니다(BR-003). `product` 표에는 브랜드·회사명 컬럼이 없습니다.
- 진열된 상품의 내용은 수정하지 않습니다(BR-018, ADR-006). `Product` 엔티티에는 내용 필드 setter가 없고, 승인된 등록 건의 수정본 저장·진열 재요청은 409 `PRODUCT_LISTED`입니다(ROC-132). 상품 내리기(`Product.hide`, `status = hidden`, ROC-131) 외의 product 수정 경로를 만들지 않습니다.
- 기업은 진열 중인 자사 상품을 승인 없이 내릴 수 있습니다(`PATCH /company/products/{productId}`, FR-048, ROC-131). 행은 지우지 않고 `status`만 `hidden`으로 바꿉니다(ADR-006). 결정 기록: `docs/adr/2026-11-02-product-hide.md`.
  - 내린 상품은 장보기 목록·검색에서 빠지고 상세는 404 `PRODUCT_NOT_FOUND`입니다(`status = 'listed'`만 조회).
  - 내린 뒤의 행동 이벤트는 없는 상품과 같이 400 `INVALID_EVENT`(`details.eventIds`)로 묶음 전체를 거부하고, 가상 주문은 400 `PRODUCT_NOT_LISTED`입니다.
  - 상품 확인이 id 중복 판정보다 먼저라, 내리기 전에 이미 저장된 이벤트를 내린 뒤 같은 id로 다시 보내도 202 `duplicates`가 아니라 400 `INVALID_EVENT`입니다. 저장된 행은 그대로 남습니다.
  - 내리기 전에 저장된 행동 이벤트·가상 주문은 그대로 남아 대시보드 집계에 쓰입니다.
  - 다시 진열(hidden → listed)하지 않습니다. 등록 건은 `approved`로 남아 수정본 저장·진열 요청도 계속 409 `PRODUCT_LISTED`입니다.
  - 내릴 때 그 상품이 후보인 진행 중 월드컵은 같은 트랜잭션에서 함께 닫습니다(`WorldCupAutoClose`, ROC-299). 다른 기업의 월드컵도 닫고, 모인 우승 결과·랭킹은 남기며, 상품을 다시 진열해도 월드컵은 다시 열지 않습니다. 응답은 바뀌지 않습니다. 결정 기록: `docs/adr/2026-11-12-world-cup-auto-close.md`.
  - 기업은 자사 상품 목록(`GET /company/products`, ROC-194)에서 진열 중·내린 상품을 함께 봅니다. 목록은 토큰의 기업 ID로만 거르고, 정지 기업은 403 `ACCOUNT_SUSPENDED`입니다(이 검사는 목록과 기업 월드컵의 후보 조회·등록·목록(ROC-287)·우승 랭킹(ROC-290)에만 있고 내리기 등 다른 기업 API는 아직 기업 상태를 보지 않습니다. 월드컵 내리기도 상품 내리기처럼 정지 기업이 할 수 있습니다). 결정 기록: `docs/adr/2026-11-04-company-product-list.md`.
  - 내릴 때 `status`·`updatedAt`과 같은 시각으로 내린 시각 `hiddenAt`을 기록합니다(V6, ROC-178). 이미 내린 상품을 다시 내려도 처음 시각 그대로입니다. 진열 중이면 NULL이고, DB CHECK가 `hidden`이면 값이 있고 `listed`면 NULL이도록 막습니다. 상품 지표의 운영 기간 끝은 진열 중이면 오늘, 내린 상품이면 `hiddenAt`의 Asia/Seoul 날짜입니다(오늘을 넘지 않음). 결정 기록: `docs/adr/2026-11-02-product-hidden-at.md`.
- 기업은 월드컵 후보로 고를 상품을 조회하고(`GET /company/world-cup-candidates`, `type` 필수, `categoryId`로 하위 카테고리까지 거르기 선택(ROC-312)), 월드컵을 등록하고(`POST /company/world-cups`, `Idempotency-Key` 필수, 후보 정확히 8개), 내 월드컵 목록을 보고(`GET /company/world-cups`), 월드컵을 내립니다(`POST /company/world-cups/{worldCupId}/close`). 공통 ADR-070(제안)을 따르고 결정 기록은 `docs/adr/2026-11-12-company-world-cup-api.md`입니다(ROC-287).
  - 4개 모두 토큰의 기업 ID로만 범위를 정하고(다른 기업의 월드컵은 목록에 없고 내리면 403 `FORBIDDEN_COMPANY`), 정지 기업은 조회·등록이 403 `ACCOUNT_SUSPENDED`입니다. 내리기는 정지 기업도 할 수 있습니다(노출을 줄이는 멱등 동작, 상품 내리기와 같음).
  - 후보는 서로 다른 진열 중 상품 8개이고 자사 테스트 상품이 1개 이상이어야 합니다. 개수가 틀리면 400 `WORLD_CUP_CANDIDATE_COUNT`, 규칙을 어기면 400 `INVALID_WORLD_CUP_CANDIDATE`(`details.reason`·`productIds`)입니다.
  - 내리기는 조건부 UPDATE로 `status`와 `closedAt`을 함께 바꾸고, 이미 닫힌 월드컵은 바꾸지 않아 닫은 시각이 처음 값 그대로입니다.
  - 후보 상품이 내려가면 그 상품이 든 진행 중 월드컵도 같은 조건으로 닫힙니다(`WorldCupAutoClose`, ROC-299). 월드컵 등록은 후보 상품 행을 `FOR SHARE`로 읽어, 상품을 내리는 중인 요청과 서로 기다리므로 내려간 상품이 든 열린 월드컵이 생기지 않습니다.
- 소비자는 진행 중인 월드컵 목록을 보고(`GET /world-cups`), 대진을 받고(`GET /world-cups/{worldCupId}`, 후보 8개), 우승 결과를 저장합니다(`POST /world-cups/{worldCupId}/results`). 공통 ADR-070(제안)과 Jira ROC-288·289를 따르고 결정 기록은 `docs/adr/2026-11-12-consumer-world-cup-api.md`입니다.
  - 3개 모두 소비자 전용입니다(기업·운영자 403 `CONSUMER_ONLY`). 목록과 상세에는 주최자·회사명·브랜드·상품 유형이 없습니다(BR-003). 목록 항목에는 대표 상품 `coverProducts` 2개(id·이름·이미지)가 붙습니다(ROC-323, 월드컵 id로 계산한 고정 2개, 표 참고).
  - 대진은 조회할 때마다 후보 순서를 서버가 섞고(`Random` 주입, 앞의 두 후보가 첫 경기), 후보 상품이 내려가 있어도 8개를 그대로 줍니다(상품을 내릴 때 그 상품이 든 진행 중 월드컵이 닫히므로 보통은 생기지 않는 상태, ROC-299). 닫힌 월드컵은 목록에 없고 상세는 404 `WORLD_CUP_NOT_FOUND`입니다.
  - 결과 저장은 같은 `id`를 한 번만 저장하고(`insert … on conflict (id) do nothing`) 이미 있으면 내용을 비교하지 않고 202 `duplicates`입니다. 이 중복 판정은 월드컵 확인(404·409)보다 먼저라서, 이미 저장된 id를 월드컵이 닫힌 뒤 다시 보내도 202입니다. 닫힌 월드컵에 새 id를 보내면 409 `WORLD_CUP_CLOSED`, 이 월드컵의 후보가 아닌 우승 상품은 400 `INVALID_INPUT`(fields `winnerProductId`)입니다.
  - 저장 트랜잭션은 월드컵 행을 `for share`로 읽어, 월드컵을 닫는 UPDATE가 저장이 끝나기를 기다립니다(닫힌 뒤에 저장되는 결과 없음). 저장 때 복합 외래 키(`worldCupResult_worldCupId_winnerProductId_fkey`) 위반만 400으로 바꾸고 다른 제약 위반은 500입니다.
  - 우승 결과는 `worldCupResult`에만 저장하고 `behaviorEvent`는 바꾸지 않습니다(BR-012).
  - 후보 상품이 내려가면 그 상품이 든 진행 중 월드컵이 같은 트랜잭션에서 닫혀 목록에서 빠지고 대진은 404 `WORLD_CUP_NOT_FOUND`, 결과 저장은 409 `WORLD_CUP_CLOSED`입니다(ROC-299, `docs/adr/2026-11-12-world-cup-auto-close.md`). 모인 우승 결과와 랭킹은 남습니다.
- 소비자와 기업은 월드컵 우승 랭킹을 봅니다(소비자 `GET /world-cups/{worldCupId}/ranking`, 기업 `GET /company/world-cups/{worldCupId}/ranking`). 공통 ADR-070 결정 12·13(제안)과 Jira ROC-290을 따르고 결정 기록은 `docs/adr/2026-11-12-world-cup-ranking-api.md`입니다.
  - 응답은 `{ completedCount, items: [{ rank, product: { id, name, imageUrl }, winCount, winRate }] }`이고 소비자·기업이 같은 모양입니다(회사명·브랜드·상품 유형 없음, BR-003). `items`는 후보 8개 모두(우승 0회 포함)이며 `winCount` 내림차순, 같으면 상품 이름 오름차순(문자 코드 순, DB 언어 설정과 무관), 이름까지 같으면 상품 id 순입니다. `rank`는 동점이어도 1~8 순번입니다.
  - `completedCount`는 그 월드컵의 `worldCupResult` 행 수라 같은 소비자가 여러 번 마친 결과도 각각 셉니다. `winRate`는 서버가 `BigDecimal`로 `winCount ÷ completedCount × 100`을 소수 첫째 자리 `HALF_UP`으로 계산한 JSON 숫자(예: 37.5)이고, 결과가 없으면 모두 `0.0`입니다. 집계는 후보 `left join` 우승 결과 `group by` SQL 한 번이라 N+1이 없습니다.
  - 닫힌 월드컵도 소비자·기업 모두 200입니다(대진 조회는 닫힌 월드컵이 404). 기업은 자사 월드컵만 보고(정지 기업 403 `ACCOUNT_SUSPENDED` → 형식 400 → 없음 404 → 다른 기업 월드컵 403 `FORBIDDEN_COMPANY`), 대시보드 지표·AI 인사이트 입력에는 우승 수를 넣지 않습니다(BR-012).

## 중복 요청 방지 (Idempotency-Key)

결정 기록: `docs/adr/2026-10-29-product-review-submit-approve.md`. 근거는 공통 ADR-012.

진열 요청·가상 주문·기업 월드컵 등록(ROC-287)은 `Idempotency-Key` 헤더가 필수입니다(가상 주문: ROC-126, `docs/adr/2026-11-02-virtual-order-idempotency.md`). 같은 계정이 같은 종류·키로 다시 요청하면 새로 실행하지 않고 처음 결과(같은 상태 코드·본문)를 돌려줍니다. 예외: V5(ROC-128) 전에 만든 가상 주문을 재생하면 항목이 `productName` 순서로 나와 처음 응답과 항목 순서가 다를 수 있고, 가상 주문 품목의 `imageUrl`·`productStatus`는 지금 상품 값이라 재생 때 다를 수 있고, `priceRating`도 재생 때 지금 평가 값입니다(ROC-309·ROC-314). 가격 평가 저장(ROC-314)은 키를 받지 않습니다(두 번째 제출이 항상 409라 재시도가 안전). 기록은 `"idempotencyRecord"` 표(V2)에 남고, 유효 기간은 아직 없습니다(만료·삭제하지 않음).

| 경우 | 응답 |
|---|---|
| 헤더 없음·공백뿐·255바이트 초과·쓸 수 없는 문자(UTF-8 한글 등) | 400 `INVALID_INPUT`, `details.fields[0].field` = `Idempotency-Key` |
| 같은 키, 같은 요청(요청 해시 같음) | 처음 결과를 그대로 재생 |
| 같은 키, 다른 요청(다른 등록 건·다른 본문) | 409 `CONFLICT`(details 없음) |
| 처음 요청이 업무 오류로 실패 | 기록이 남지 않아 같은 키로 다시 보내면 다시 실행 |

키 값은 실제 Tomcat에서 이렇게 들어옵니다(`SubmitIdempotencyKeyHttpTests`로 확인).

- 앞뒤 공백·탭은 서버 앞단(Tomcat)에서 잘립니다. `" abc "`와 `"abc"`는 같은 키입니다.
- 헤더 바이트는 한 바이트당 한 글자(ISO-8859-1)로 읽힙니다. 그래서 255자 상한은 헤더 값 255바이트입니다.
- UTF-8 한글은 Spring Security 방화벽이 거부해 400입니다. 통과하는 비ASCII(예: `é`)도 다른 글자(`Ã©`)로 읽힙니다. 키는 ASCII(예: `submit-{uuid}`)로 만듭니다.

새 API에서 쓰는 방법(`common.idempotency.IdempotencyService`):

```java
// 컨트롤러: @RequestHeader로 받지 않고 헤더 공급자를 넘긴다.
service.create(account, targetId, IdempotencyService.header(request), body);

@Transactional
public Result create(AuthenticatedAccount account, UUID targetId, Supplier<String> keyHeader, Request body) {
	Target target = targets.findByIdForUpdate(targetId).orElseThrow(...); // 404. 업무 행 잠금은 execute 전에
	Ownership.requireOwnedBy(account, target.getCompanyId());            // 403 — 헤더 검사보다 먼저
	String key = IdempotencyService.requireKey(keyHeader);               // 400
	String hash = IdempotencyService.hash("POST", "/api/v1/...", targetId.toString(), canonical(body));
	Outcome outcome = idempotency.execute(account, IdempotentRequestType.VIRTUAL_ORDER, key, hash,
			() -> doCreate(target, body).getId());  // 재생이면 실행하지 않음. 업무 조건·생성은 여기서, 기존 행을 새로 잠그지 않음
	// 재생이어도 현재 상태로 만들지 않고 처음 응답과 같은 값으로 만든다.
	// 예: 진열 요청은 그 사이 승인됐어도 status를 언제나 "pending"으로 준다(productdraft/dto/SubmitResponse).
	return firstResponseOf(outcome.resourceId());
}
```

- 컨트롤러는 `@RequestHeader`로 받지 않고 `IdempotencyService.header(request)`를 넘깁니다. `@RequestHeader`로 받으면 헤더 누락 400이 404·403보다 먼저 나가고, 방화벽이 거부하는 값(UTF-8 한글 등)은 500이 됩니다.
- `execute`는 호출한 쪽 트랜잭션 안에서만 부릅니다(작업과 기록이 함께 커밋·롤백). 같은 키의 동시 요청은 advisory lock으로 줄을 서서 한 번만 실행됩니다(`IdempotencyServiceTests`).
- **잠금 순서: 업무 행 잠금은 `execute` 전에 잡고, action 안에서는 기존 행을 새로 잠그지 않습니다**(`SELECT … FOR UPDATE` 등). 새 행 INSERT와 이미 잠근 행의 UPDATE는 괜찮습니다. action 안에서 행을 잠그면 그 행을 먼저 잡고 같은 키를 기다리는 다른 요청과 교착이 됩니다.
- 재생 응답은 현재 상태가 아니라 처음 응답을 다시 만든 것이어야 합니다. 처음 응답에 들어가는 값이 나중에 바뀔 수 있으면(상태 등) 그 값을 고정값으로 쓰거나 처음 값을 다시 읽을 수 있게 둡니다.
- 요청 종류를 늘리면 `IdempotentRequestType`과 마이그레이션의 `"requestType"` CHECK를 함께 바꿉니다.

## DB 스키마

**[표·컬럼·관계 한눈에 보기 →](https://claude.ai/artifact/J8wEEWvnegcP7b6HeXWQ8U)** (V7 기준 표 16개, 컬럼 131개, 외래 키 25개. V8 뒤 컬럼 136개, V9 뒤 137개, V10 뒤 표 17개·컬럼 148개·외래 키 27개. V11·V12 뒤 같음(제약·시드만 추가). V13 뒤 표 20개·컬럼 166개·외래 키 32개(월드컵 표 3개). V14는 CHECK만 바꿔 같고, V15 뒤 컬럼 165개(`worldCup`의 주최자 종류 컬럼 제거). V16 뒤 표 21개·컬럼 174개·외래 키 34개(새 표 `productImageGeneration`). V17 뒤 표 22개·컬럼 178개·외래 키 35개(새 표 `priceRating`). 저장소의 `docs/db-schema.html`은 V17 반영, 링크 페이지는 V9 기준이라 다시 게시가 필요합니다. ERD, 영역별 표 카드, 표·컬럼 검색)

- 페이지 원본은 `docs/db-schema.html`입니다. 링크가 열리지 않으면 이 파일을 내려받아 브라우저로 열어도 됩니다(ERD 그림은 링크 페이지에서만 그려집니다).
- 마이그레이션을 추가하면 `docs/db-schema.html`의 `DOMAINS` 데이터도 함께 고치고 페이지를 다시 게시합니다.
- 마이그레이션 파일: `src/main/resources/db/migration/V<번호>__<설명>.sql`. 적용된 파일은 고치지 않고, 바꿀 내용은 다음 번호 파일로 추가합니다.
- 여러 브랜치가 같은 번호(예: V2)를 쓰면 병합 뒤 Flyway가 기동에 실패하거나 한쪽이 적용되지 않습니다. 새 번호를 쓰기 전에 develop과 진행 중인 브랜치(가상 주문 등)의 번호를 확인하고, 겹치면 나중에 병합하는 쪽이 번호를 올립니다. V2는 `idempotencyRecord`(ROC-114), V3은 `virtualOrder.totalAmount` bigint 변경(ROC-112 개선), V4는 연령대 5구간(ROC-165), V5는 가상 주문 항목 순서 `virtualOrderItem.position`(ROC-128), V6은 상품 내린 시각 `product.hiddenAt`(ROC-178), V7은 수정본 핵심 특징 `productRevision.keyFeatures` 추가·`companyDescription` 삭제·`description` 필수(ROC-172), V8은 상품 전체 중량 `productRevision`·`product`의 `totalAmount`·`amountUnit`과 카테고리 단위 `category.amountUnit`(ROC-180), V9는 카테고리 가격 통계 중앙값 `categoryPriceStat.medianPrice`와 상태·가격 CHECK, 가격 칸 설명을 100g(ml)당 기준으로 바꾼 것(ROC-123), V10은 AI 인사이트 완료 결과 `aiInsight`(ROC-203), V11은 카테고리 네이버 코드 `category.naverCategoryCode` NOT NULL·UNIQUE·공백 금지(ROC-227), V12는 카테고리 49개 시드(ROC-228), V13은 상품 월드컵 표 3개 `worldCup`·`worldCupCandidate`·`worldCupResult`(ROC-286), V14는 멱등 요청 종류 CHECK에 `world_cup_create` 추가(ROC-287), V15는 월드컵 기업 전용(주최자 종류 컬럼 제거, ROC-316), V16은 대표 이미지 생성 기록 `productImageGeneration`·`imageType` generated(ROC-303), V17은 가격 평가 표 `priceRating`(ROC-314)입니다.
- V6은 `hidden`이면 `hiddenAt`이 있어야 한다는 CHECK를 더합니다. 옛 인스턴스가 V6 뒤에 상품을 내리면 CHECK 위반으로 실패하므로, 배포할 때 옛 인스턴스를 멈춘 뒤 새 인스턴스를 띄웁니다(`docs/adr/2026-11-02-product-hidden-at.md`).
- V7은 `productRevision.companyDescription` 컬럼을 지웁니다. 옛 인스턴스가 V7 뒤에 수정본을 저장하면 없는 컬럼으로 실패하므로, 같은 방식으로 옛 인스턴스를 멈춘 뒤 새 인스턴스를 띄웁니다(`docs/adr/2026-11-03-revision-key-features.md`).
- V8은 NULL 허용 컬럼만 더해 옛 인스턴스가 실패하지는 않습니다. 다만 옛 인스턴스가 그 사이 저장한 수정본은 전체 중량이 없어 진열 요청 전에 다시 저장해야 하고, 옛 인스턴스가 승인한 상품은 `totalAmount`가 NULL로 남으므로 같은 방식으로 옛 인스턴스를 멈춘 뒤 새 인스턴스를 띄웁니다(`docs/adr/2026-11-03-product-total-amount.md`).
- V9는 `categoryPriceStat`만 바꾸고 옛 인스턴스는 이 표를 쓰지 않아 함께 떠 있어도 실패하지 않습니다. V9 전에 사람이 넣은 행은 가격 칸이 모두 NULL인 `insufficient` 행만 통과합니다. `ok` 행이나 가격 칸이 하나라도 든 `insufficient` 행이 있으면 새 CHECK 때문에 V9가 실패하고 V8에 머물므로, 행을 지우지 말고 출처를 확인합니다(`docs/adr/2026-11-03-category-price-stats.md`).
- V10은 새 표 `aiInsight`만 만들고 옛 인스턴스는 이 표를 쓰지 않아 함께 떠 있어도 실패하지 않습니다(`docs/adr/2026-11-05-insight-result-reuse.md`).
- V11은 기존 카테고리를 고치지 않습니다. 네이버 코드가 없거나(NULL·공백) 겹치는 카테고리가 하나라도 있으면 그 수를 알리며 실패하고 V10에 머물러 **앱이 기동하지 않습니다**. dev RDS 등에 배포하기 전에 V11 파일 주석의 SELECT 두 개로 확인하고, 있으면 올바른 코드를 채웁니다(`docs/adr/2026-11-06-category-naver-code-constraint.md`).
- V12는 카테고리 49개(식품 → 5개 → 세부 43개)를 넣습니다. 새 DB는 CSV id(1–39, 50–59)로, 이미 같은 코드가 있으면 새로 넣지 않고 이름·상위·정렬·단위만 맞추며 id와 `isOpen`은 그대로 둡니다. 목록에 없는 카테고리는 건드리지 않습니다. 같은 상위 아래 같은 이름인데 코드가 다른 행이 있으면 실패하고 V11에 머뭅니다(`docs/adr/2026-11-06-category-seed.md`).
- V13은 새 표 `worldCup`·`worldCupCandidate`·`worldCupResult`만 만들고 옛 인스턴스는 쓰지 않아 함께 떠 있어도 실패하지 않습니다. 후보 정확히 8개는 DB가 강제하지 않고 월드컵을 만드는 서비스가 검사하며, 우승 상품이 그 월드컵의 후보인지는 `(worldCupId, winnerProductId)` 복합 외래 키가 막습니다(`docs/adr/2026-11-12-world-cup-schema.md`, 공통 ADR-070 제안).
- V15는 월드컵을 기업만 만들게 `worldCup`의 주최자 종류 컬럼과 그 CHECK·`worldCup_companyId_check`를 없애고 `companyId`를 NOT NULL로 바꿉니다. 운영진 월드컵(`companyId` NULL)이 하나라도 있으면 지우지 않고 그 수를 알리며 실패하고 V14에 머뭅니다(만드는 경로가 없어 없을 것으로 봅니다. 있으면 결과 → 후보 → 월드컵 순으로 확인해 지운 뒤 다시 기동). V15 뒤 옛 코드는 `ddl-auto=validate` 때문에 재기동하지 못하고 V15는 되돌릴 수 없어(롤백은 새 번호 마이그레이션으로 컬럼 재추가 또는 DB 복구) 옛 인스턴스를 먼저 내리고 새 인스턴스를 올립니다(`docs/adr/2026-11-12-world-cup-company-only.md`, ROC-316).
- V16은 새 표 `productImageGeneration`을 만들고 `productImage.imageType` 제약에 `generated`를 더합니다(ROC-303). 제약을 바꾸는 동안 `productImage`가 잠깐 잠기지만(`lock_timeout` 5초) 옛 인스턴스는 새 표를 쓰지 않고 `imageType`도 `upload`로만 넣으므로 함께 떠 있어도 실패하지 않습니다. V16 뒤 표 21개·컬럼 174개·외래 키 34개입니다(`SchemaMigrationTests`가 같은 수를 확인).
- V17은 새 표 `priceRating`만 만들고 옛 인스턴스는 쓰지 않아 함께 떠 있어도 실패하지 않습니다. 같은 주문·상품에 평가는 한 번만(기본 키 `(virtualOrderId, productId)`), 주문 품목이 지워지면 평가도 함께 지워집니다(`on delete cascade`). 행동 이벤트(`behaviorEvent`)에는 넣지 않습니다(`docs/adr/2026-11-12-price-rating.md`, ROC-314).
- 표·컬럼 이름은 camelCase라 SQL에서 큰따옴표로 감쌉니다(`select "productId" from "behaviorEvent"`). JPA는 필드 이름을 그대로 큰따옴표로 쓰도록 설정했습니다(`application.properties`).
- Hibernate는 스키마를 만들지 않고(`ddl-auto=validate`) 엔티티가 마이그레이션 결과와 맞는지만 검사합니다.
- 엔티티를 만들 때는 표 이름과 연관 컬럼 이름을 직접 적습니다. 적지 않으면 클래스 `Consumer`가 표 `"Consumer"`로, 연관 필드가 `consumer_id`로 매핑되어 기동할 때 검사에 실패합니다.
  - `@Table(name = "productDraft")`, `@JoinColumn(name = "companyId")`
- DB 스키마를 바꾸면 Confluence 데이터 스키마 문서도 함께 고칩니다.

## 인증

결정 기록: `docs/adr/2026-10-29-jwt-auth.md`.

- 위 표의 가입·로그인·갱신·로그아웃(소셜 로그인 포함), 샘플 API, `GET /actuator/health`, `GET /actuator/prometheus`(`ACTUATOR_EXPOSURE`로 켠 환경만, ROC-326)만 인증 없이 부릅니다(가입 1단계 `POST /api/v1/companies/bizno-check` 포함). 나머지는 `Authorization: Bearer {accessToken}`이 필요합니다.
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
| `/idea-analyses/**`, `/product-images/**`, `/product-image-generations/**`, `/product-drafts/**`, `/intro-drafts/**` (#11~18, 대표 이미지 생성 ROC-303) | 401 | 403 | 가능 | 403 | `FORBIDDEN` |
| `/company/**` (#23·24·31·32) | 401 | 403 | 가능 | 403 | `FORBIDDEN` |
| `/ai-jobs/**` (#33) | 401 | 403 | 가능 | 403 | `FORBIDDEN` |
| `/operator/**` (#19~22) | 401 | 403 | 403 | 가능 | `FORBIDDEN` |
| `/products/**` (#25·26) | 401 | 가능 | 403 | 가능 | `FORBIDDEN` |
| `/virtual-orders/**`(가격 평가 저장 `/virtual-orders/{id}/price-ratings` 포함, ROC-314), `/events/**` (#27~30) | 401 | 가능 | 403 | 403 | `CONSUMER_ONLY` |
| `/world-cups/**` (월드컵 조회·우승 랭킹·결과 저장, ROC-288·289·290, 명세 번호 없음) | 401 | 가능 | 403 | 403 | `CONSUMER_ONLY` |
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
| `Ownership.requireOrderOwner(account, order.getConsumerId())` | 가상 주문 상세·가격 평가 저장 | 403 `FORBIDDEN_ORDER` |
| `Ownership.requireOperator(account)` → 운영자 ID | 진열 심사(심사한 운영자 기록, 경로 규칙의 이중 확인) | 403 `FORBIDDEN` |

```java
@GetMapping("/api/v1/company/products/{productId}/metrics")
MetricsResponse metrics(@PathVariable UUID productId, @AuthenticationPrincipal AuthenticatedAccount account) {
	// 없는 자원은 각 API의 404 코드(명세 오류 표, 아직 ErrorCode에 없으면 API를 만들 때 추가)로 응답한다. 상품은 PRODUCT_NOT_FOUND.
	// 실제 구현: dashboard/service/ProductMetricsService(ROC-134)
	Product product = products.findById(productId).orElseThrow(() -> new BusinessException(ErrorCode.PRODUCT_NOT_FOUND));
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

## AI 서버 호출 (ROC-185)

결정 기록: `docs/adr/2026-11-04-ai-server-client.md`. 근거는 AI 서버 API 명세서 §3, 공통 ADR-001·011·013·014·019.

`ai/client/AiServerClient`가 AI 서버(`/ai/v1`)를 부르는 유일한 곳입니다. 접수 `submit(path, body, requestId)`(202 `{jobId, type, status}`)와 작업 조회 `getJob(jobId, requestId)`(`{jobId, type, status, traceId, attempts?, result?, error?}`)만 있고, 인사이트 같은 호출별 입력 형식은 부르는 쪽(ROC-186·187)이 정합니다(인사이트 입력은 아래 「AI 인사이트 입력」).

- **호출 전 권한 확인(자사 상품인지 등)은 부르는 쪽 책임입니다.** 클라이언트는 확인하지 않습니다.
- 모든 요청에 `X-Request-Id`(인자로 받은 requestId, 백그라운드 스레드에서도 쓰도록 요청에서 꺼내 넘깁니다. 비면 새로 만들고 WARN), `Accept: application/json`, 토큰이 있으면 `Authorization: Bearer`를 싣습니다. 토큰 값은 로그·예외에 남지 않습니다.
- 연결 3초·응답 5초(`rocket.ai.connect-timeout`·`read-timeout`), **재시도하지 않습니다**(ADR-014. 접수 POST를 다시 보내면 같은 작업이 둘 생김).
- `path`·`jobId`에 사용자 입력을 그대로 넣지 않습니다. `path`는 `/`로 시작하고 `?`·`#`·`..`가 없어야 하고, `jobId`는 `[A-Za-z0-9_-]{1,64}`만 받으며 어기면 `IllegalArgumentException`입니다. `AI_BASE_URL`이 `/ai/v1`로 끝나거나 userinfo·query·fragment가 있으면 기동하지 않습니다.
- AI 오류의 `message`는 500자, `details`는 8KB·중첩 5단계까지만 전달하고(넘으면 `traceId`·`attempts`만), FAILED 작업의 `error`에도 같습니다.

| AI 서버 응답·상황 | backend 응답 |
|---|---|
| 공통 오류 형식의 4xx·5xx(400, 404 `JOB_NOT_FOUND`, 503 `AI_BUDGET_EXCEEDED` 등) | 같은 상태·`code`·`message`·`details`(`requestId`는 backend 값). `ForwardedErrorException` |
| AI의 401·403(서비스 간 인증 실패) | 503 `AI_UNAVAILABLE`(원래 상태·code는 서버 WARN 로그) |
| 연결 실패, 주소 미설정, 형식을 알 수 없는 응답(JSON 아님·`error` 없음·모르는 `status`·요청과 다른 `jobId`·리다이렉트) | 503 `AI_UNAVAILABLE` |
| 응답 시간 초과 | 504 `AI_TIMEOUT` |

## AI 인사이트 접수·작업 조회 (ROC-186)

결정 기록: `docs/adr/2026-11-04-insight-jobs.md`. 근거는 API 명세서 §11·§12, 공통 ADR-007·013·014·039·040·043(제안).

API는 위 「API」 표의 `POST /company/products/{productId}/insights`와 `GET /ai-jobs/{jobId}`입니다. 작업 상태·결과는 DB·Redis가 아니라 **backend 서버 메모리**(`ai/job/store/AiJobStore`)에 보관 기간을 두고 임시로 둡니다(인사이트 완료 결과만 예외로 DB에도 저장, 아래 ROC-203).

- **갱신은 조회할 때만 합니다.** 작업 조회 때 저장된 작업이 `CREATED`·`RUNNING`이면 AI 서버를 불러 메모리를 갱신하고, 끝난 작업(`COMPLETED`·`FAILED`)은 AI를 다시 부르지 않습니다. 스케줄러가 없으므로 아무도 조회하지 않은 작업은 AI가 끝냈어도 메모리에서는 진행 중으로 남지만, 같은 키로 다시 접수하면 먼저 갱신해 봅니다.
- **보관 기간 24시간(접수 시각 기준), 최대 2,000건**(`rocket.ai.jobs.*`, 임시값). 상한을 넘으면 가장 오래된 끝난 작업부터 지우고, 진행 중 작업만으로 꽉 차면 새 접수를 503 `AI_UNAVAILABLE`로 거절합니다. **서버를 재시작하면 작업이 사라지고**(조회는 404 `JOB_NOT_FOUND`), 서버가 둘 이상이면 서버마다 따로입니다(지금은 1대 전제).
- 같은 기업·상품·기간의 진행 중 작업이 있으면 돌려주기 전에 AI에 한 번 물어 갱신하고(작업 조회와 같은 갱신), 아직 진행 중이면 새로 만들지 않고 같은 `jobId`를 202로 줍니다. 끝났거나 AI가 모르면 새 작업을 만들고(오늘 접수해 `COMPLETED`로 끝난 작업은 ROC-203 재사용으로 그 결과를 줌), 갱신이 실패(503·504)하면 기존 작업을 그대로 돌려줍니다. 같은 키의 접수만 서로 기다려(키별 잠금) 동시에 와도 AI는 한 번만 부르고, 다른 키의 접수는 서로 기다리지 않습니다. AI가 이미 보관 중인 `jobId`를 주면 덮어쓰지 않고 503 `AI_UNAVAILABLE`입니다.
- **운영자 알림**: 작업이 `FAILED`가 된 것을 처음 본 순간 작업당 한 번 ERROR 로그 `AI_JOB_FAILED jobId=… traceId=… type=insight code=… attempts=… occurredAt=… requestId=…`를 남깁니다(기업·상품·소비자 ID·지표 값 없음). 알림 채널이 정해지면 `AiJobFailureNotifier` 구현만 바꿉니다.
- 테스트는 가짜 AI 서버(`support/FakeAiServer`, `FakeAiServerConfiguration`)로 AI 서버 요청·응답을 확인합니다. TC-AUTH-009(다른 기업의 인사이트 접수·작업 조회 거부)는 `auth.feature`에 연결돼 있습니다.

## AI 인사이트 실패 오류 코드 (ROC-213)

결정 기록: `docs/adr/2026-11-09-insight-failure-codes.md`. 근거는 ROC-211(AI 최종 실패 코드), ai ADR `2026-11-09-insight-no-data-threshold`, 공통 ADR-013·014·040·045.

`GET /ai-jobs/{jobId}`는 type=insight 작업이 `FAILED`이면 AI의 오류를 **사용자용**으로 바꿔 `error`에 담습니다(HTTP는 항상 200). 보관소에는 AI의 원래 오류를 그대로 두고 응답할 때만 바꿉니다. 설명 초안·1차 분석은 AI 오류를 그대로 줍니다.

| AI 코드(ROC-211) | 상황 | 응답 `error.code` | 응답 `error.message`(서버 고정) |
|---|---|---|---|
| `NO_DATA` | 표본 부족: 고유 조회자 0명이거나 없음(`details: {}`) | `NO_DATA` | 아직 수집된 반응이 없습니다. (접수 때 422 `NO_DATA`와 같은 문구) |
| `INSIGHT_VALIDATION_FAILED` | 3번 시도, 마지막 시도가 검증 실패 | `INSIGHT_FAILED` | 인사이트를 만들지 못했습니다. 잠시 후 다시 시도해 주세요. |
| `AI_UNAVAILABLE` | LLM 일시 오류 3번 실패 또는 설정 오류 | `INSIGHT_FAILED` | 〃 |
| `INTERNAL_ERROR` | 그 밖의 예외 | `INSIGHT_FAILED` | 〃 |
| 그 밖의 코드·코드 없음·`error` 없음 | | `INSIGHT_FAILED` | 〃 |

- `error.details`는 `traceId`(식별자 모양일 때만)와 `attempts`(AI가 `details`에 정수로 줬을 때만)뿐이고 값이 없는 키는 뺍니다. 그래서 `NO_DATA`에는 `attempts`가 없습니다. AI가 쓴 `message`와 `failedAttempts`는 브라우저에 보내지 않습니다.
- 예: `{ "jobId": "job-1", "type": "insight", "status": "FAILED", "traceId": "run-9", "createdAt": "…", "error": { "code": "INSIGHT_FAILED", "message": "인사이트를 만들지 못했습니다. 잠시 후 다시 시도해 주세요.", "details": { "traceId": "run-9", "attempts": 3 } } }`
- **실패 원인 찾기**: 작업이 `FAILED`가 된 것을 처음 본 순간 작업당 한 번 WARN 로그 `AI_JOB_FAILURE_DETAIL jobId=… type=insight traceId=… aiCode=… userCode=… reasons=… requestId=…`를 `AI_JOB_FAILED` 바로 뒤에 남깁니다. `jobId=<jobId> `로 찾으면 AI의 오류 코드(`aiCode`), 사용자에게 간 코드(`userCode`), 시도별 사유 종류(`reasons`, 예 `1:schema,2:llm:Timeout`)가 나옵니다. 사유는 첫 `:` 앞 종류만 남기고(`llm`은 예외 종류 이름도) LLM 응답 조각·한글 문장·숫자는 남기지 않습니다. 사유를 모르면 `reasons=none`입니다.

## AI 인사이트 결과 저장과 같은 날 재사용 (ROC-203)

결정 기록: `docs/adr/2026-11-05-insight-result-reuse.md`. 근거는 공통 ADR-053(ADR-007의 예외).

- 인사이트 작업이 `COMPLETED`가 된 것을 backend가 처음 보면(작업 조회·같은 키 재접수의 갱신) 결과를 DB `aiInsight`(V10)에 한 번 저장합니다. `FAILED` 작업과 AI 입력은 저장하지 않습니다.
- 같은 기업·상품·기간(정규화한 `from`·`to`)을 **같은 날(KST, 접수 시각 기준)** 다시 접수하면 AI를 부르지 않고 저장된 `jobId`를 202 `status: "COMPLETED"`로 줍니다. KST 자정이 지나면 새로 만듭니다. 권한·`NO_DATA` 확인은 재사용보다 먼저입니다.
- `GET /ai-jobs/{jobId}`는 메모리에 없으면(서버 재시작·24시간 지남) DB에서 완료 결과를 찾아 줍니다(작업을 만든 기업만).
- 저장된 결과는 생성 기록 목록·상세(`GET /company/products/{productId}/insights`, `.../insights/{insightId}`)로 읽습니다(ROC-230, `docs/adr/2026-11-09-insight-history.md`).
- 진행 중 작업·중복 방지·실패 알림은 위 메모리 보관 규칙 그대로입니다. 접수한 뒤 서버가 재시작되면 그 작업의 완료 결과는 저장되지 않습니다.

## AI 인사이트 입력 (ROC-187)

결정 기록: `docs/adr/2026-11-04-insight-input.md`. 근거는 ai#67 확정 명세(`docs/api/insight-input.md`, ai 저장소), 공통 ADR-016·029·030(제안)·040.

인사이트 접수가 AI 서버를 부를 때 본문은 `{ productId, from, to, unit: "week", input }`입니다. `input`은 backend가 대시보드와 같은 계산으로 만들고(AI 서버는 값을 고치거나 계산하지 않음) AI 서버는 이를 그대로 프롬프트와 수치 검사에 씁니다.

- **계산은 접수마다 한 번**: 기존 확인(역할 → 상품 → 소유 → 기간) 뒤 `ProductMetricsService.metrics(…, "week")`를 한 번 부르고, 그 결과로 NO_DATA(`core.uniqueViewers` 0명)를 판단하고 `input`도 만듭니다. 중복 접수에서도 계산은 합니다. AI 호출·잠금 대기는 그 읽기 트랜잭션이 끝난 뒤입니다.
- **`input`**: `range`(대시보드 `range` = 운영 기간과 겹치는 기간, `unitLabel` `"주"`)·`collectionBasis`·`smallSampleRule`("고유 조회자 30명 미만", 숫자는 설정값)·`smallSample`·`metrics`·`smallSampleGroups`·`keyTargetGroups`(대시보드와 같은 전환율 순)·`keyTargetGap`(`{ code }`, 후보가 2개 미만이면 키 없음, ROC-212)·`judgements`. 최상위 `from`·`to`와 중복 방지 키는 정규화한 요청 기간 그대로입니다. 기업 ID·소비자 ID·상품명·기업 입력 문장·`previous`·`trend[].days`는 넣지 않습니다.
- **`metrics`는 `한국어 지표 이름 → 숫자`**입니다. 이름은 `{앞말} {지표}`(앞말: 없음·`2026-10-19 주`·`연령대 20대`·`성별 여`·`연령대·성별 20대·여`), 단위는 이름 끝 `(%)`·`(원)`. 비율은 대시보드 값 × 100(다시 반올림 없음, `0.153` → `15.3`), 값이 없는 지표(조회자 0명 칸의 전환율·구간, 노출 없음, 가격 위치 없음, 카테고리 비교 없음)는 `null`·`0`이 아니라 키를 뺍니다. 카테고리 비교 지표 2개(ROC-199)는 `같은 카테고리 기존 상품 평균 가상 구매 전환율(%)`(`categoryBaseline.conversionRate` × 100)과 `기존 상품 대비 상대 반응(배)`(`categoryBaseline.ratio` 그대로, × 100 하지 않음)입니다. 같은 카테고리 다른 테스트 상품 평균 2개(ROC-235, 공통 ADR-060 제안)는 `같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)`(`categoryBaseline.testProducts.conversionRate` × 100)과 `같은 카테고리 다른 테스트 상품 평균 고유 조회자 수`(`testProducts.uniqueViewers` 그대로)이며, 기존 카테고리 비교 키 바로 뒤에 놓입니다. `testProducts`가 `null`(다른 기업 2곳 미만)이면 두 키 모두, 전환율이 `null`이면 전환율 키만 뺍니다. 평균의 95% 구간은 넣지 않습니다. 고객군 비교 지표 2종(ROC-212, 공통 ADR-058 제안)은 `{앞말} 전체 대비 배수(배)`(`proposed.segmentRatios[].ratio` 그대로, × 100 하지 않음, 칸의 전환율·구간 바로 뒤, 값이 없는 칸은 키 생략)와 `핵심 타깃 1·2위 전환율 차이(%p)`(`proposed.keyTargetGap.diff` × 100, 마지막 고객군 지표 뒤, 후보가 2개 미만이면 키 생략)입니다. 이름은 `insight/service/InsightMetricNames` 한 곳에 있습니다.
- ai 서버는 11/6(ROC-94)부터 `input`을 받습니다. 그 전에는 모르는 필드로 무시됩니다.

## 대표 이미지 생성 (ROC-303)

계약의 원문은 ai 저장소 ADR `2026-11-12`(대표 이미지 생성: 상품 정보로만 카테고리별 스타일 1장 생성, 재시도 2회, 적용하지 않은 생성 이미지 정리)와 Confluence 공통 ADR-072(제안)입니다. 그 문서에 없던 backend 내부 결정(동시 완료 처리, 중복 접수 잠금, 응답 크기 상한, 정리 순서 등)은 `docs/adr/2026-11-12-product-image-generation.md`에 있습니다. 코드는 `imagegeneration/` 패키지입니다.

**흐름**: 기업이 `POST /product-image-generations`로 요청하면 backend가 입력·횟수·하루 상한을 검사하고 AI 서버 `POST /ai/v1/image-drafts`에 접수합니다(설명 초안과 같은 서버 메모리 보관소 `AiJobStore`, 작업 type `image_draft`). 화면은 `GET /ai-jobs/{jobId}`를 폴링합니다. 작업 조회는 **AI가 `COMPLETED`를 처음 줄 때** 그 자리에서 `ImageDraftResultHandler`(`AiJobProgressHandler`의 `beforeStore`)로 다음을 합니다.

1. `result.image.base64`를 풀어 `ImageFormat`으로 **WebP인지 내용으로 다시 검사**합니다(AI가 적은 `mimeType`은 믿지 않음. WebP가 아니거나 `rocket.product-image.max-bytes`를 넘으면 실패).
2. 저장소에 `product-images/{imageId}.webp`로 올립니다(트랜잭션 밖, 이미지 업로드와 같은 `ImageStorage`).
3. `productImage`(`imageType = generated`, `companyId` = 요청 기업) 저장과 생성 기록 `completed`를 한 트랜잭션으로 합니다. DB가 실패하면 올린 파일을 지웁니다(보상 삭제).
4. 결과를 `{ image: { id, url, mimeType }, style, check, attemptNo, remainingRetries }`로 바꿔 보관소에 넣습니다. **base64는 응답에도 보관소에도 남기지 않습니다**(`promptVersion`·크기도 싣지 않음). `style`은 `package`·`combo`만 받고 그 밖이면 `null`입니다. `check.result`는 `pass`·`warn`·`unchecked`만 받고 그 밖이거나 `check`가 객체가 아니면 `{ result: "unchecked", reasons: [] }`로 바꿉니다. `check.reasons`는 `brand_trace`·`extra_text`·`title_mismatch`·`props`만 남기고 **계약 밖·문자열이 아닌 항목만 버립니다**(`result`와 나머지 사유는 그대로, 중복은 한 번, 배열이 아니면 빈 목록). `check`는 결과에만 싣고 DB에 저장하지 않으며 `warn`이어도 막지 않습니다.

저장에 실패하면(base64·형식 오류, 업로드·DB 실패, 생성 기록 없음) 작업을 `FAILED`(`UPLOAD_FAILED`)로 보이고 기록은 `failed`(횟수에 넣지 않음)로 둡니다. AI 작업이 `FAILED`(`IMAGE_GENERATION_FAILED`·`RESULT_EXPIRED`)이거나 AI가 작업을 모른다고(404) 하면 기록을 `failed`로 바꿉니다. 같은 작업을 동시에 조회해도 이미지는 한 번만 저장합니다(작업 ID로 고른 잠금 안에서 처리, 서버 한 대 전제).

**적용**: 기업이 결과의 `image.id`를 수정본 저장의 `mainProductImageId`에 넣습니다. 새 적용 API는 없고, 생성 이미지의 `companyId`가 요청 기업이라 기존 소유 검사(`ProductDraftService.usableImageId`)를 그대로 통과합니다(`ImageGenerationApplyApiTests`가 생성 → 적용 → 진열 요청 → 승인까지 확인).

**횟수·상한**(`ImageGenerationLimits`, 순수 규칙):

- 횟수를 세는 단위는 생성 그룹(`generationGroupId`, 같은 기업의 기록만)이고 **그룹당 최대 3회**(처음 1회 + 재시도 2회)입니다. `failed`가 아닌 시도만 세고, `requested`인 채 **10분이 지난 기록은 실패로 보아** 횟수·진행 중 검사에서 빼며 요청을 처리할 때 `failed`로 바꿉니다(그 기업의 모든 그룹). 그 뒤 AI 완료가 확인되면 정상 저장하고 `completed`로 바꿉니다.
- 입력 지문(`ImageInputFingerprint`) = `name`·`keyFeatures`(앞뒤 공백 제거, 안쪽 연속 공백 하나로), `categoryId`, `keywords`(정리 후 정렬)를 정규화한 JSON의 SHA-256. **그룹의 마지막 완료된 시도(시도한 순서 기준)와 지문이 같으면** 409 `IMAGE_INPUT_UNCHANGED`입니다. 실패한 시도와는 비교하지 않습니다.
- 기업 하루 상한 `rocket.image-generation.daily-limit-per-company`(기본 20, Asia/Seoul 날짜): 그날 그 기업의 **요청 전체**(그룹 무관, `failed`와 10분 지난 `requested` 포함)가 상한 이상이면 429입니다. 그룹 3회 규칙은 `failed`와 10분 지난 `requested`를 세지 않지만 하루 상한은 모두 셉니다. 하루 상한은 새 그룹 우회와 결과 미조회 반복을 막는 안전장치라 모든 요청을 셉니다(사용자 결정 2026-11-12, 공통 ADR-072 결정 5(3판)·ai ADR `2026-11-12-image-generation-daily-limit-counting.md`에 반영됨).
- 접수 응답의 `attemptNo`는 횟수에 넣는 몇 번째 시도인지(1~3), `remainingRetries`는 3 − `attemptNo`입니다. 판정부터 기록 추가까지는 기업 단위 잠금으로 직렬화합니다(같은 그룹을 두 번 눌러도 접수는 한 번).

**정리 작업**(`GeneratedImageCleaner`, 1시간마다): `imageType = generated`이고 만든 지 24시간 이상이고 어떤 `productRevision.mainProductImageId`·`product.mainProductImageId`도 가리키지 않는 이미지를, 이미지마다 짧은 트랜잭션에서 **행을 먼저 지우고**(대상 조건을 그 `delete` 문장에서 다시 평가) 지운 행이 있을 때만 저장소 파일을 지웁니다. 커밋 전인 수정본 저장이 그 이미지를 가리키고 있으면 삭제가 그 트랜잭션을 기다리다 외래 키에 막혀 건너뛰고(WARN) 파일은 그대로 둡니다(파일을 먼저 지우면 파일만 없는 이미지를 수정본이 가리키게 됩니다). 저장소 삭제가 실패하면 행을 남기고 ERROR 로그(이미지 ID만)를 쓴 뒤 다음 실행에서 다시 시도합니다. 업로드·운영 제작 이미지는 대상이 아닙니다. 생성 기록은 지우지 않고 `productImageId`만 NULL이 됩니다(횟수·입력 지문 유지). `productImage`를 가리키는 표는 `product`·`productRevision`·`productImageGeneration`뿐입니다(`productDraft`는 가리키지 않음). 수정본 저장이 이미지를 확인한 뒤 저장하기 전에 정리 작업이 그 이미지를 지워 외래 키(`productRevision_mainProductImageId_fkey`)에 걸리면 500이 아니라 400 `INVALID_INPUT`(`mainProductImageId`)입니다.

| 설정 | 기본값 | 설명 |
|---|---|---|
| `rocket.image-generation.daily-limit-per-company` | 20 | 기업 하루 상한. 1보다 작으면 기동하지 않음 |
| `rocket.image-generation.cleanup.enabled` | true | 정리 스케줄 실행 여부. 테스트는 false로 두고 `GeneratedImageCleaner#cleanup()`을 직접 부름 |
| `rocket.image-generation.cleanup.interval` | 1h | 실행 간격(고정 지연, `SchedulingConfigurer`). 0 이하면 기동하지 않음 |
| `rocket.image-generation.cleanup.min-age` | 24h | 만든 지 이 시간이 지난 것만 지움. 0 이하면 기동하지 않음 |
| `rocket.image-generation.cleanup.initial-delay` | 1m | 기동 뒤 첫 실행까지 |

| 오류 | HTTP | details |
|---|---|---|
| `IMAGE_GENERATION_LIMIT` | 409 | `{ maxAttempts: 3 }` |
| `IMAGE_INPUT_UNCHANGED` | 409 | - |
| `IMAGE_GENERATION_DAILY_LIMIT` | 429 | `{ limit: 20 }`(설정값) |
| `IMAGE_GENERATION_IN_PROGRESS` | 409 | - |
| 작업 조회의 `error.code` `UPLOAD_FAILED` | (작업 `FAILED`, HTTP 200) | 저장 실패. 기록은 `failed`라 횟수에 넣지 않음 |

- 작업 조회 응답 크기: `AiServerClient`는 AI 응답 본문을 기본 1MiB까지만 읽지만(`getJob(jobId, requestId)`), `image_draft`는 `AiJobProgressHandler.maxResponseBytes()`로 **`rocket.product-image.max-bytes`(5MB)의 base64 길이 + JSON 여유 64KiB**(약 6.7MiB)까지 읽습니다(`getJob(jobId, requestId, maxResponseBytes)`). 다른 작업 종류와 접수·이어 보내기 호출은 1MiB 그대로입니다. 상한을 넘는 응답은 503 `AI_UNAVAILABLE`이고 WARN 로그에는 `limitBytes`만 남깁니다(본문 금지). 상한 안이지만 최대 크기(5MB)를 넘는 이미지는 읽은 뒤 저장하지 않고 `UPLOAD_FAILED`로 실패시킵니다.
- **확인 필요(동시성 전제)**: 기업 단위 잠금(`ImageGenerationService`)과 작업 잠금(`ImageDraftResultHandler`)은 JVM 안의 잠금이라 **서버 1대 전제**입니다(2대 이상이면 같은 그룹 중복 접수·같은 작업의 이중 저장을 막지 못합니다. AI 작업 보관소가 서버 메모리라 같은 전제입니다). 또 기업 단위 잠금은 AI 접수(HTTP, 최대 `rocket.ai.read-timeout` 5초) 동안, 작업 잠금은 S3 업로드(최대 30초) 동안 잡힌 채 기다려 같은 기업의 다른 요청·같은 작업의 동시 조회가 그동안 대기합니다. 서버를 늘리거나 대기가 문제가 되면 DB 잠금(어드바이저리 락·부분 유니크 인덱스)으로 바꿉니다.
- **확인 필요(메모리)**: 이미지가 든 작업 조회 응답은 최대 약 6.7MiB이고, 읽을 때 응답 바이트 배열·JSON 트리·base64 문자열·해독한 이미지 바이트가 한꺼번에 살아 있어 일시 메모리가 응답 크기의 몇 배(대략 3~4배 이상으로 추정)까지 쓰일 수 있습니다. 측정하지 않았습니다. 동시에 조회하는 이미지 작업이 많으면 힙을 확인합니다.
- **확인 필요(입력 길이)**: `name`·`keyFeatures`·`keywords`의 길이 상한이 없습니다(설명 초안·수정본 저장과 같음, ROC-172). 길이가 긴 입력은 AI 비용·프롬프트 크기와 입력 지문 계산(정규화 JSON)으로 그대로 이어집니다.
- 테스트: `imagegeneration/` 아래 단위 테스트(지문·판정)와 API 테스트(가짜 AI 서버·메모리 저장소 `support/FakeImageStorage`), `migration/ImageGenerationMigrationTests`. DB 저장 실패·정리와 수정본 저장의 경합은 DDL 없이 `ProductImageRepository`를 `@MockitoSpyBean`으로 감시해 만듭니다(`ImageGenerationFailureInjectionApiTests`). TC 시나리오(`.feature`)는 아직 없습니다(`TC 시나리오 없음: ROC-303`).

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
- AI 서버가 공통 오류 형식으로 돌려준 오류는 `ForwardedErrorException`(상태·code·message·details 그대로)으로 던지면 같은 모양으로 나갑니다. `ErrorCode`에 없는 code(`JOB_NOT_FOUND` 등)도 실을 수 있는 이 경우에만 씁니다(`docs/adr/2026-11-04-ai-server-client.md`).
- 기능별 오류 코드(`REQUIRED_FIELD_MISSING`, `FORBIDDEN_COMPANY`, `REVIEW_ALREADY_PENDING` 등)는 API 명세서의 각 API 오류 표를 보고 `ErrorCode`에 추가합니다.

## 로그

결정 기록: `docs/adr/2026-11-02-request-error-logging.md`. 근거는 공통 ADR-018·ADR-019, API 명세서 §13.

요청을 처리하는 동안 남긴 줄 앞에는 그 요청의 `requestId`가 붙습니다(`logging.pattern.level=%5p [%X{requestId:-}]`). 기동·종료 로그처럼 요청 밖에서 남긴 줄과, 필터 밖으로 나간 예외를 컨테이너(Tomcat)가 남기는 오류 로그는 `[]`처럼 requestId가 비어 있을 수 있습니다. 그런 예외는 `AccessLogFilter`가 requestId를 붙여 ERROR로 한 번 더 남깁니다. 형식은 텍스트 그대로이고, JSON 전환과 보관 기간은 아직 정하지 않았습니다.

| 언제 | 레벨·로거 | 형식 |
|---|---|---|
| 모든 요청이 끝날 때(접근 로그) | INFO `access` (`/actuator/**`는 DEBUG) | `GET /api/v1/products 200 12ms`, 오류 응답이면 끝에 ` code=PRODUCT_NOT_FOUND` |
| 4xx 오류 응답(Security 단계 401·403 포함) | WARN `GlobalExceptionHandler` | `code=PRODUCT_NOT_FOUND reason=상품을 찾을 수 없습니다.`, 검증 오류는 `code=INVALID_INPUT reason=MethodArgumentNotValidException fields=[name]` |
| 5xx 오류 응답 | ERROR `GlobalExceptionHandler` + 스택 | `code=INTERNAL_ERROR Unhandled exception`, 업무 오류는 `code=UPLOAD_FAILED reason=…` |
| 예외 처리기에 닿기 전 필터에서 난 예외 | ERROR `AccessLogFilter` + 스택 | `Request failed outside the exception handler`, 접근 로그는 500 |
| AI 작업이 `FAILED`가 된 것을 처음 확인했을 때(운영자 알림, ROC-186) | ERROR `LoggingAiJobFailureNotifier`(스택 없음, 작업당 한 번) | `AI_JOB_FAILED jobId=… traceId=… type=insight code=… attempts=… occurredAt=… requestId=…`. 기업·상품·소비자 ID·지표 값·AI 메시지는 남기지 않음. 식별자 모양이 아닌 traceId는 `(unrecognized)`(ROC-118), AI가 준 `code`도 `[A-Za-z0-9_]{1,64}`가 아니면 `(unrecognized)`(null은 `null`, ROC-213, 모든 작업 종류) |
| AI 작업을 접수해 보관한 직후·인사이트가 진행 중 작업을 돌려줄 때(ROC-118) | INFO `AiJobLog` | `AI_JOB_ACCEPTED jobId=… type=… status=… requestId=…`, 재사용은 `AI_JOB_REUSED`(같은 필드) |
| 작업 조회 갱신으로 상태나 traceId가 바뀌었을 때만(ROC-118, 2초 폴링마다 남기지 않음) | INFO `AiJobLog` | `AI_JOB_UPDATED jobId=… type=… from=RUNNING to=COMPLETED traceId=… requestId=…`(그 조회의 requestId, 내부 상태 `WAITING`도 그대로, FAILED면 traceId가 없을 때 오류 details의 값). 식별자 모양이 아닌 traceId는 `(unrecognized)` |
| 인사이트 작업이 `FAILED`가 된 것을 처음 확인했을 때, `AI_JOB_FAILED` 바로 뒤(ROC-213) | WARN `AiJobLog`(작업당 한 번, type=insight만) | `AI_JOB_FAILURE_DETAIL jobId=… type=insight traceId=… aiCode=… userCode=NO_DATA\|INSIGHT_FAILED reasons=1:schema,2:llm:Timeout requestId=…`. 사유 종류 토큰만 남기고 AI 메시지·LLM 응답 조각·한글 문장·숫자는 남기지 않음. 식별자 모양이 아닌 `aiCode`·`traceId`는 `(unrecognized)`, 사유를 모르면 `reasons=none` |
| AI가 인사이트 접수를 400 `INVALID_INPUT`으로 거절(backend 요청 버그, ROC-186) | ERROR `InsightService` + 이어서 `GlobalExceptionHandler` 500 | AI의 `message`·`details`는 이 로그에만 남고 응답에는 없음 |

```
2026-11-02T11:40:12.345+09:00  WARN [req_25772636bf21] … c.n.r.c.error.GlobalExceptionHandler : code=PRODUCT_NOT_FOUND reason=상품을 찾을 수 없습니다.
2026-11-02T11:40:12.346+09:00  INFO [req_25772636bf21] … access                               : GET /api/v1/products/e0260c90-… 404 9ms code=PRODUCT_NOT_FOUND
```

**남기지 않는 것** (기본 로그 레벨 기준)
- 접근 로그에는 요청·응답 본문, 헤더(`Authorization` 포함), 쿼리스트링, 쿠키(`refreshToken` 포함)를 남기지 않습니다. 접근 로그의 경로는 쿼리스트링을 뺀 값이고, 경로의 UUID는 남습니다. 라이브러리 로거를 DEBUG·TRACE로 켜면 요청 URL(쿼리스트링 포함) 등이 따로 찍힐 수 있습니다(아래 「운영에서 켜지 않는 로그 레벨」).
- 비밀번호, 사업자등록번호 원문(하이픈 유무 모두), accessToken·refreshToken·signupToken, 소셜 로그인 인가 code·제공자 토큰·client secret, API 키
- 오류 `details`, 검증 오류의 입력 값과 거부 문구(필드 이름만 남김), Spring·Jackson 예외 메시지(요청 값이 섞여 예외 클래스 이름만 남김)
- 토큰 검증 실패 이유는 DEBUG에서도 예외 클래스 이름과 OAuth2 오류 코드(`InvalidBearerTokenException invalid_token`, `BadJwtException`)만 남깁니다.
- 비밀번호·사업자등록번호·토큰은 이 저장소(`com.naeilmarket.rocket`)·Spring Security DEBUG와 Spring Web TRACE를 켠 상태에서도 남지 않는 것을 테스트로 확인합니다(`RequestLoggingApiTests`). 그래서 토큰·비밀번호·사업자등록번호가 든 요청·응답 DTO는 `toString`에서 그 값을 가립니다. 새 DTO를 만들 때도 같게 합니다.

새 로그를 추가할 때도 위 값을 넣지 않습니다. 예외 메시지를 그대로 남기기 전에 메시지에 요청 값이나 외부 응답 원문이 섞이는지 확인합니다.

**운영에서 켜지 않는 로그 레벨**
- `org.springframework.security` DEBUG 이하: 라이브러리 예외 메시지를 그대로 찍습니다.
- `org.springframework.web` DEBUG 이하: 요청 URL(쿼리스트링 포함), 본문 객체, 컨트롤러 인자를 찍습니다.
- `org.hibernate.orm.jdbc.bind` TRACE: SQL 바인딩 값(사업자등록번호 원문 등)을 그대로 찍습니다. 테스트 확인 대상에서도 뺐습니다.

**requestId로 찾는 법**
1. 프론트가 받은 오류 본문의 `error.requestId`나 응답 헤더 `X-Request-Id` 값을 받습니다.
2. 로그에서 `[req_…]`로 검색하면 그 요청의 접근 로그(메서드·경로·상태·시간·code)와 WARN·ERROR(원인·스택)가 함께 나옵니다.

```bash
grep "\[req_25772636bf21\]" app.log
```

- 들어온 `X-Request-Id`는 쓰지 않고 요청마다 새로 만듭니다.

**AI 작업 찾기 (requestId → jobId → traceId, ROC-118)** 결정 기록: `docs/adr/2026-11-05-ai-job-request-log.md`.
1. 접수 응답의 requestId로 `AI_JOB_ACCEPTED`(인사이트 재접수면 `AI_JOB_REUSED`)를 찾아 `jobId`를 얻습니다.
2. `jobId=<jobId> `로 `AI_JOB_UPDATED`(상태 전이·traceId·각 조회의 requestId)와 `AI_JOB_FAILED`, 실패한 인사이트의 `AI_JOB_FAILURE_DETAIL`(AI 코드·사유 종류, ROC-213), 1차 분석 네이버 단계 로그를 찾습니다. 조회 requestId는 접수 때와 다른 값입니다.
3. `traceId`로 LangSmith·AI 서버 로그를 찾습니다. AI 서버에는 같은 requestId가 `X-Request-Id`로 갑니다.

```bash
grep "AI_JOB_ACCEPTED.*requestId=req_25772636bf21" app.log
grep "jobId=job-7f3c… " app.log
```

## 구조

```
src/main/resources/db/migration/
├── V1__init_schema.sql                      초기 스키마(표 15개)
├── V2__idempotency_record.sql               멱등 요청 기록 "idempotencyRecord"(진열 요청·가상 주문 공용)
├── V3__virtual_order_total_amount_bigint.sql 가상 주문 합계 "virtualOrder"."totalAmount" integer → bigint
├── V4__age_group_five_groups.sql            연령대 6구간 → 5구간(10대~40대, 50대+). 기존 50대·60세 이상 행은 50대+로 옮김
├── V5__virtual_order_item_position.sql      가상 주문 항목 순서 "virtualOrderItem"."position"(요청 items 순서). 기존 행은 productName, productId 순으로 채움
├── V6__product_hidden_at.sql                상품 내린 시각 product."hiddenAt"(지표 운영 기간 끝). 기존 hidden 행은 updatedAt으로 채움, status와 함께 CHECK
├── V7__product_revision_key_features.sql    수정본 핵심 특징 "keyFeatures" 추가, companyDescription 삭제, description NOT NULL
├── V8__product_total_amount.sql             상품 전체 중량 "totalAmount"·"amountUnit"(수정본·상품, NULL 허용·짝 CHECK), 카테고리 단위 category."amountUnit"(아이스크림만 ml)
├── V9__category_price_stat_median.sql      가격 통계 중앙값 "categoryPriceStat"."medianPrice", ok면 네 가격 NOT NULL·insufficient면 모두 NULL, 25%≤중앙값≤75% CHECK, 100g(ml)당 설명
├── V10__ai_insight.sql                      AI 인사이트 완료 결과 "aiInsight"(ADR-007 예외·ADR-053). 같은 날 같은 키 한 행, jobId UNIQUE
├── V11__category_naver_code_not_null_unique.sql  카테고리 네이버 코드 NOT NULL·UNIQUE·공백 CHECK(ADR-032). 코드 없음·중복이 있으면 고치지 않고 실패
├── V12__category_seed.sql                   카테고리 49개 시드(ADR-032 결정 2, category.csv). 코드 기준으로 맞춤, id·isOpen 유지, 시퀀스 뒤로
├── V13__world_cup.sql                       상품 월드컵 표 3개 "worldCup"·"worldCupCandidate"·"worldCupResult"(ADR-070). 우승 결과는 (월드컵, 우승 상품)이 후보 표를 가리키는 복합 외래 키, 후보 8개는 서비스가 검사
├── V14__idempotency_world_cup_create.sql    멱등 요청 종류 CHECK에 world_cup_create(기업 월드컵 등록)를 더함(V2 원본은 고치지 않음)
├── V15__world_cup_company_only.sql          월드컵은 기업만: "worldCup"의 주최자 종류 컬럼 제거, "companyId" NOT NULL(ROC-316). 운영진 월드컵이 있으면 고치지 않고 실패
├── V16__product_image_generation.sql        대표 이미지 생성 기록 표 "productImageGeneration" + "productImage".imageType에 generated(ROC-303). 그룹 3회·입력 지문·하루 상한(요청 전체)의 근거
└── V17__price_rating.sql                    가격 평가 "priceRating"(ROC-314). 주문 품목(주문+상품) 한 쌍에 한 번, rating CHECK expensive·fair·cheap.

src/main/resources/content-check/
└── banned-terms.txt                         문구 검사 금지어 예시 목록(팀 검토 필요)

src/main/java/com/naeilmarket/rocket/
├── RocketApplication.java
│
│   기능 폴더마다 같은 계층 폴더를 둡니다(해당 클래스가 있는 것만).
│   요청 흐름: controller(dto) → service(dto) → persistence → DB, entity는 JPA 엔티티·도메인 enum·값 객체
│   목록·조회 전용 SQL(ProductDraftListQuery·ShoppingProductQuery)은 응답 모양 그대로 dto를 돌려준다. dto는 화면과 주고받는 타입만 두고,
│   Service·persistence 안에서만 쓰는 결과 값은 그 계층에 둔다(예: ContentHit, ReceivedEvent, BehaviorEventRecordResult)
│     controller/   REST API      dto/          요청·응답 record      entity/   엔티티·enum
│     persistence/  Repository·조회 SQL·커서    service/  업무 로직    config/   설정(@Configuration·Properties)
│
├── hello/                                   샘플 API(HelloController) — 기능 API를 만들면 삭제
├── consumer/                                소비자
│   ├── controller/ConsumerController        소셜 로그인·가입 완료·내 계정 API
│   ├── dto/                                 OAuthLoginRequest, ProfileRequest, OAuthLoginResponse(기존·신규 소비자 응답) 등
│   ├── entity/                              Consumer, ConsumerIdentity, AgeGroup, Gender, OAuthProvider
│   ├── persistence/                         ConsumerRepository, ConsumerIdentityRepository
│   ├── service/                             가입(ConsumerSignupService), 소셜 로그인(ConsumerOAuthLoginService), 가입 완료·내 계정(ConsumerAccountService)
│   └── oauth/                               제공자 클라이언트(카카오·네이버·Google), 설정(rocket.oauth.*)
├── company/                                 기업: 가입·로그인 API(CompanyController)·서비스, Company 엔티티,
│                                            사업자등록번호 형식(숫자 10자리)·마스킹(entity/BizRegNo)
├── operator/                                운영자: 로그인 API(OperatorController)·서비스, Operator 엔티티
├── auth/                                    토큰 갱신·로그아웃 API(AuthController), 갱신 때 계정 상태 확인(service/TokenRefreshService)
├── category/                                카테고리 엔티티(읽기 전용)·Repository, 목록 API(controller/CategoryController,
│                                            service/CategoryService: depth·sortOrder·id 순서, ROC-173), 가격 참고 통계 API(같은 컨트롤러,
│                                            service/CategoryPriceStatService·persistence/CategoryPriceStatQuery: 조회 때 계산, ROC-123)
├── product/                                 진열 상품 엔티티(Product, 승인 때 생성, hide로 내리기)·Repository,
│                                            자사 상품 내리기 API(controller/CompanyProductController, service/CompanyProductService),
│                                            자사 상품 목록 API(같은 컨트롤러, service/CompanyProductListService·persistence/CompanyProductListQuery: 조인 한 번, ROC-194)
├── productimage/                            대표 이미지 업로드
│   ├── controller/ · dto/                   ProductImageController, ProductImageResponse
│   ├── entity/ · persistence/               ProductImage, ProductImageRepository
│   ├── service/                             ProductImageService, 내용(매직 바이트·최소 구조)으로 형식 판정(ImageFormat)
│   ├── config/ProductImageProperties        최대 크기 설정(rocket.product-image.*)
│   └── storage/                             저장소 추상화 ImageStorage, local(폴더)·s3(AWS SDK) 구현, rocket.storage.* 설정
├── productdraft/                            상품 등록 건·진열 요청·운영자 심사
│   ├── controller/                          ProductDraftController(기업), OperatorProductReviewController(운영자 심사)
│   ├── dto/                                 요청·응답 record, 등록 건 목록 항목(ProductDraftListItem)
│   ├── entity/                              ProductDraft, ProductRevision, ProductCheck, ProductReview
│   ├── persistence/                         Repository들, 목록 조회 SQL(ProductDraftListQuery·ProductReviewListQuery), 목록 커서(ProductDraftCursor, 임시)
│   └── service/                             등록 건·수정본(ProductDraftService), 수정본 문구 검사(ProductCheckService),
│                                            진열 요청·심사 목록·상세·승인(ProductReviewService)
├── contentcheck/                            금지어 목록 읽기(config/ContentCheckConfig, rocket.content-check.*)·매칭과 검사 결과(service/BannedTermMatcher, ContentHit)
├── ai/client/                               AI 서버 호출 클라이언트(ROC-185, docs/adr/2026-11-04-ai-server-client.md). AiServerClient(submit·sendToJob·getJob), 설정 AiProperties(rocket.ai.*),
│                                            응답 AiJobAccepted·AiJob·AiJobError·AiJobStatus. 권한 확인은 부르는 쪽, 재시도 없음
├── ai/job/                                  AI 작업 조회 API와 서버 메모리 보관(ROC-186, docs/adr/2026-11-04-insight-jobs.md)
│   ├── controller/ · dto/                   AiJobController(GET /ai-jobs/{jobId}), AiJobResponse
│   ├── service/                             소유 확인·진행 중 작업만 AI에 물어 갱신(AiJobService, 종류별 후처리 AiJobProgressHandler), 운영자 알림 지점(AiJobFailureNotifier, 구조화 로그 구현 LoggingAiJobFailureNotifier), 접수·재사용·갱신 INFO 로그 형식(AiJobLog, ROC-118)
│   └── store/                               메모리 보관소(AiJobStore: 접수 기준 TTL·상한·갱신 규칙, StoredAiJob 사본), 설정 AiJobProperties(rocket.ai.jobs.*)
├── insight/                                 AI 인사이트 접수(ROC-186)·AI 입력(ROC-187)·생성 기록 목록·상세(ROC-230). controller/InsightController, dto/InsightAcceptedResponse·InsightHistoryResponse·AiInsightInput,
│                                            service/InsightHistoryService(생성 기록 목록·상세, AI 호출 없음), service/InsightService(확인 순서·기간 정규화·대시보드 계산 한 번·NO_DATA·같은 날 완료 결과 재사용·같은 기업·상품·기간 중복 방지·AI 접수),
│                                            service/AiInsightInputMapper·InsightMetricNames(대시보드 응답 → AI 입력 input, 지표 이름 상수),
│                                            완료 결과 저장(ROC-203): service/InsightResultHandler(첫 COMPLETED 때 저장, 메모리에 없는 작업 DB 조회)·InsightJobTargets(접수한 작업의 상품·기간),
│                                            persistence/AiInsightRepository·AiInsight("aiInsight" JDBC)
├── ideaanalysis/                            1차 아이디어 분석 접수와 네이버 단계(ROC-195, docs/adr/2026-11-04-idea-analysis.md). IdeaAnalysisController·IdeaAnalysisService(접수),
│                                            IdeaAnalysisProgressHandler(작업 조회 때 WAITING이면 네이버 조회 → naver-results 제출을 스레드풀에 한 번, 완료 결과에 oneLiner·priceStats),
│                                            NaverResultsCollector·NaverResults(본문), IdeaAnalysisRecords(작업별 메모리 기록), IdeaAnalysisProperties(rocket.idea-analysis.*)
├── naver/                                   네이버 데이터랩 쇼핑인사이트(NaverDatalabClient)·검색광고(NaverSearchAdClient, HMAC 서명) 클라이언트, 설정 NaverProperties(rocket.naver.*),
│                                            조회 기간 NaverPeriod(지난주 일요일까지 N주). 실패는 예외가 아니라 errorCode(TIMEOUT·AUTH·RATE_LIMITED·HTTP_ERROR), 재시도 없음
├── introdraft/                             상품 설명 초안 생성 접수(ROC-196, docs/adr/2026-11-04-intro-draft.md). IntroDraftController·IntroDraftService(검사 규칙은
│                                            productdraft/service/ProductInputRules, 작업 보관은 ai/job/store), dto/IntroDraftRequest·IntroDraftAcceptedResponse
├── imagegeneration/                         대표 이미지 생성 요청과 완료 처리·정리(ROC-303, ai 저장소 ADR 2026-11-12). ImageGenerationController·ImageGenerationService(접수),
│                                            ImageGenerationLimits(횟수·상한·진행 중 판정)·ImageInputFingerprint(입력 지문), ImageDraftResultHandler(작업 조회 때 완료 저장·결과 변환),
│                                            GeneratedImageCleaner·GeneratedImageCleanupScheduling(적용하지 않은 생성 이미지 정리), persistence/ 생성 기록(JDBC), 설정 ImageGenerationProperties
├── event/                                   행동 이벤트 수집
│   ├── controller/ · dto/                   BehaviorEventController, 묶음 요청·응답(EventBatchRequest·EventBatchResponse)
│   ├── entity/                              BehaviorEventType, NewBehaviorEvent(저장할 행)
│   ├── persistence/                         묶음 저장·id 중복 판정(BehaviorEventRecorder, JDBC 구현, 결과 BehaviorEventRecordResult)
│   └── service/                             소비자 상태·상품 확인, 서버 값 채우기(BehaviorEventService), 필수값 검사(ReceivedEventParser → ReceivedEvent)
├── shopping/                                장보기 상품 목록·상세 API(controller/ShoppingProductController)·service/ShoppingProductService. 엔티티 없이 조회 전용 SQL
│                                            (persistence/ShoppingProductQuery)로 읽고, 응답(dto)에 기업 정보를 넣지 않는다. 카테고리와 하위 카테고리 조건 SQL은 persistence/CategorySubtreeCondition이고 기업 월드컵 후보 조회(ROC-312)도 쓴다
├── virtualorder/                            가상 주문 저장. 실제 결제 없음, 같은 트랜잭션에서 품목마다 virtual_purchase 이벤트 기록(ROC-117, 공통 ADR-028)
│   │                                        items 최대 50개(51개부터 400 INVALID_INPUT, fields: items), 합계 totalAmount는 long(bigint)
│   │                                        (docs/adr/2026-10-30-virtual-order-limits.md)
│   │                                        Idempotency-Key 필수: 같은 키·같은 본문은 주문 스냅샷으로 처음 201 재생, 다른 본문 409 CONFLICT,
│   │                                        (V5 전 주문의 재생은 항목이 productName 순서라 처음 응답과 순서가 다를 수 있음)
│   │                                        PRODUCT_NOT_LISTED는 details.productIds(docs/adr/2026-11-02-virtual-order-idempotency.md, ROC-126)
│   │                                        본인 주문 목록·상세 조회, 항목은 position(요청 순서) 순(docs/adr/2026-11-02-virtual-order-lookup.md, ROC-128)
│   │                                        본인 주문 누적 합계 GET /virtual-orders/summary(ROC-338, docs/adr/2026-11-14-virtual-order-summary.md)
│   ├── controller/ · dto/                   VirtualOrderController, VirtualOrderRequest·VirtualOrderResponse·VirtualOrderListResponse·VirtualOrderSummaryResponse
│   ├── persistence/                         엔티티 없이 JDBC로 저장·조회(VirtualOrderStore), 목록 커서(VirtualOrderCursor), orderNo 일별 순번(VirtualOrderNumberGenerator)
│   └── service/                             VirtualOrderService, 요청 검사(VirtualOrderRequestValidator), 요청 해시 정규화(VirtualOrderRequestHash)
│                                            응답 품목에 imageUrl·productStatus(ROC-309)·productType·priceRating(ROC-314)을 품목 쿼리 하나에 조인해 읽음(N+1 없음)
├── pricerating/                             가상 주문 품목 가격 평가 저장(ROC-314, docs/adr/2026-11-12-price-rating.md, FR-028·SCR-012). 새 표 priceRating(V17), 행동 이벤트 아님
│   ├── controller/ · dto/                   PriceRatingController(POST /virtual-orders/{id}/price-ratings, 경로·본문을 문자열·JSON으로 받음), PriceRatingResponse
│   ├── persistence/                         엔티티 없이 JDBC(PriceRatingStore): 주문 품목의 상품 종류, insert … on conflict do nothing, 이미 저장된 평가 읽기
│   └── service/                             PriceRatingService(소비자 상태 → 형식 → 주문 404·403 → 품목 404·기존 상품 400 → 저장·409), 형식 검사(PriceRatingRequest)
├── dashboard/                               기업 대시보드 상품 지표·추이·고객군·소표본·서버 판정(ROC-134·135·136·137·138, docs/adr/2026-11-02-dashboard-core-metrics.md·dashboard-trend.md·dashboard-segments.md·dashboard-small-sample.md·2026-11-03-dashboard-judgements.md·2026-11-12-price-survey.md). 원천은 behaviorEvent, 가격 평가 분포(ROC-317)만 priceRating
│   ├── controller/ · dto/                   ProductMetricsController, ProductMetricsResponse(range·collection·core·conversionRate·trend·segments·proposed(끝에 priceSurvey), core·trend·segments 칸의 smallSample)
│   ├── persistence/                         집계 SQL(ProductMetricsQuery: core는 consumerId별로 한 번 묶어 행 수·고유 수·고유 노출자·노출과 조회가 모두 있는 소비자를 한 번에, trend는 KST 칸·칸별 첫 조회·전환까지 SQL에서,
│   │                                        segments는 grouping sets로 세 축을 한 번에, 수집 점검(조회 없는 구매자), 인덱스 productId·eventType·occurredAt,
│   │                                        가격 평가 분포는 주문 시각 기준, 주문 품목 상품 인덱스에서 시작(기본 계획은 priceRating을 한 번 읽음, ADR 2026-11-12-price-survey §7))
│   └── service/                             소유 확인·기간 해석(ProductMetricsService), KST 날짜 기간·운영 기간(KstDateRange),
│                                            전환율 HALF_UP·null(ConversionRate), 소표본 판정(SmallSampleRule), 단위 day·week와 주 월요일(MetricsUnit), 추이 빈 칸·days(TrendCells),
│                                            고객군 0 칸·enum 순서·교차 이름(SegmentCells),
│                                            서버 판정 묶음(ProposedMetricsBuilder: WilsonInterval·SampleStageRule·KeyTargetRule·TrendJudgement,
│                                            임시 문구 JudgementLabels), 수집 점검 기준(CollectionCheckRule), 가격 위치(PricePositionCalculator, ROC-123 계산 호출),
│                                            가격 평가 분포 비율·소표본(PriceSurveyRule, 설정 small-sample-price-ratings)
├── worldcup/                                상품 월드컵(ROC-286 저장 계층, ROC-287 기업 API, ROC-288·289 소비자 API, ROC-290 우승 랭킹 API, ROC-299 상품 내림 시 자동 닫기, 공통 ADR-070 제안)
│   ├── controller/                          CompanyWorldCupController(후보 조회·등록·내 월드컵 목록·내리기·우승 랭킹, 기업 전용 /company/**), ConsumerWorldCupController(목록·대진 조회·우승 랭킹)·WorldCupResultController(우승 결과 저장), 소비자 전용 /world-cups/**
│   ├── dto/                                 WorldCupCandidateItem·WorldCupCandidateListResponse, CompanyWorldCupItem(등록·목록·내리기 공통 항목, asJustCreated)·CompanyWorldCupListResponse, ConsumerWorldCupItem·ConsumerWorldCupListResponse·ConsumerWorldCupDetail·ConsumerWorldCupCandidate(소비자 조회), WorldCupResultResponse(saved·duplicates), WorldCupRankingResponse·WorldCupRankingItem·WorldCupRankingProduct(우승 랭킹, 소비자·기업 공통)
│   ├── entity/                              WorldCup·WorldCupCandidate(복합 키 WorldCupCandidateId) JPA 엔티티, NewWorldCupResult(저장할 우승 결과 행)
│   ├── persistence/                         WorldCupRepository·WorldCupCandidateRepository(JpaRepository), 우승 결과 추가·id 중복 판정(WorldCupResultRepository, JDBC),
│   │                                        후보 상품 조회·후보 검증용 상품 행(WorldCupProductQuery), 기업 월드컵 목록(completedCount 포함)·소유 확인·조건부 닫기(CompanyWorldCupQuery), 소비자 목록·대진 후보(ConsumerWorldCupQuery), 결과 저장 전 확인·월드컵 for share 잠금(WorldCupResultQuery), 후보 아님 제약 판별(WorldCupResultConstraints), 후보별 우승 수 집계 SQL 한 번(WorldCupRankingQuery)
│   └── service/                             기업 상태 확인(ActiveCompanyGuard: 401·정지 403), 후보 목록(CompanyWorldCupCandidateService),
│                                            등록·목록·내리기(CompanyWorldCupService, 멱등 WORLD_CUP_CREATE), 상품이 내려갈 때 그 상품이 든 진행 중 월드컵 닫기(WorldCupAutoClose, ROC-299), 등록 본문 검증·요청 해시(WorldCupCreateRequest),
│                                            소비자 목록·대진(ConsumerWorldCupService, 후보 섞기), 결과 저장(WorldCupResultService: 중복 먼저·월드컵 404·409·후보 400), 결과 본문 검증(WorldCupResultRequest), 월드컵 ID 형식 검사 공용(WorldCupIds), 우승 랭킹(WorldCupRankingService: 기업 정지 403·형식 400·없음 404·소유 403 순, winRate 계산), 후보 섞기 난수원(WorldCupConfig의 worldCupRandom)은 worldcup 패키지 루트
└── common/
    ├── config/SecurityConfig.java           Spring Security 설정(공개 경로, Bearer 인증, 401·403 공통 오류 형식)
    ├── config/ClockConfig.java              애플리케이션 시계(Clock.systemUTC). "오늘"이 필요한 코드가 받는다. 테스트는 support/MutableClock으로 바꾼다
    ├── config/PasswordHashConfig.java       scrypt PasswordEncoder
    ├── config/JwtProperties.java            JWT 설정(rocket.jwt.*)
    ├── error/ErrorCode.java                 공통·기능별 오류 코드와 HTTP 상태
    ├── error/BusinessException.java         업무 규칙 위반 예외
    ├── error/ForwardedErrorException.java  AI 서버가 돌려준 오류를 상태·code 그대로 전달하는 예외
    ├── error/ErrorResponse.java             { "error": { ... } } 응답 형식
    ├── error/GlobalExceptionHandler.java    예외 → 공통 오류 형식
    ├── persistence/UniqueConstraints.java   UNIQUE 제약 위반 → 업무 오류 코드 변환용
    ├── idempotency/IdempotencyService.java  Idempotency-Key 검사·요청 해시·같은 키 재생(IdempotentRequestType: product_submit·virtual_order·world_cup_create)
    ├── security/PasswordHasher.java         해시 계산·검증, 동시 계산 수 제한(rocket.password-hash.max-concurrent)·대기 상한(max-wait, 넘으면 429), 로그인용 더미 해시 비교
    ├── security/RoleAccessRules.java        경로별 역할 규칙, 역할 불일치 403 코드(FORBIDDEN·CONSUMER_ONLY)
    ├── security/Ownership.java              토큰 계정으로 소유 확인(FORBIDDEN_COMPANY·FORBIDDEN_ORDER), 운영자 확인(requireOperator)
    ├── security/JwtTokenService.java        JWT 발급·검증(access·refresh·signup)
    ├── security/AuthTokenIssuer.java        로그인·가입 응답의 accessToken과 refreshToken 쿠키
    ├── security/AuthenticatedAccount.java   인증된 계정(id, role). AccountRole: consumer·company·operator
    ├── web/RequestIdFilter.java             requestId 발급(newRequestId), X-Request-Id 헤더
    └── web/AccessLogFilter.java             요청마다 접근 로그 한 줄(메서드·경로·상태·ms·오류 code)

src/test/java/com/naeilmarket/rocket/        main과 같은 패키지에 둡니다. API(HTTP) 테스트는 기능의 controller/,
                                             단위 테스트는 대상 클래스의 패키지, 여러 곳이 쓰는 도우미는 support/·기능 폴더 바로 아래
```

## 다음 단계

설계 문서(데이터 스키마·아키텍처) 기준으로 다음 의존성이 더 필요합니다.

- AI 작업 상태·인사이트 중복 요청 확인은 Redis 없이 서버 메모리(TTL)로 한다(공통 ADR-043). AI 서버 호출 클라이언트(ROC-185)와 인사이트 접수·작업 조회·서버 메모리 보관(ROC-186)은 만들었다. AI 입력용 집계 변환(ROC-187)은 만들었다(접수가 대시보드 계산 결과로 `input`을 만들어 AI 요청 본문에 담음) 설명 초안 접수(ROC-196)도 같은 보관소·작업 조회를 쓴다
