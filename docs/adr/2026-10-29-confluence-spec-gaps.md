# Confluence 명세와 다르게·새로 정한 구현 결정 모음 (명세 갱신 대상)

- 상태: 확정(계속 갱신)
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-102·103·107·108·109·110·113·114·119·121·125·126·129·130·131·132·137·172·173·175·176·178·180, Confluence 데이터 스키마(3538955) · 백엔드 API 명세서(3440715, 초안) · 공통 ADR(4390926), 아래 표의 저장소 ADR

## 배경
ROC-102~ROC-132를 구현하면서 Confluence 문서에 없거나 "미정"이던 항목을 정했고, 일부는 문서(초안)와 다르게 구현했다.
팀 규칙상 스키마·API를 바꾸면 관련 명세도 함께 고쳐야 하지만, 이번에는 Confluence 원문을 직접 고치지 않고 이 저장소에 기록하기로 했다(사용자 결정, 2026-10-29).
각 결정의 자세한 내용은 Task별 ADR에 있고, 이 문서는 명세 담당자가 Confluence에 옮길 때 쓸 목록이다.
이 목록은 Confluence 명세를 갱신하기 전까지 Task마다 항목을 더해 계속 갱신한다.

## 결정
Confluence 원문은 그대로 두고, 아래 목록을 명세 갱신의 기준으로 삼는다. 구현이 기준이며, Confluence에 옮길 때 이 표의 ADR을 근거로 쓴다.

### 데이터 스키마 (3538955)

| 항목 | 문서 | 구현 | 근거 ADR · PR |
|---|---|---|---|
| 표 수 | 표 15개 · 관계 25개 · 컬럼 121개 | `idempotencyRecord` 표 추가(V2) → 표 16개 · 컬럼 129개 | product-review-submit-approve · #49 |
| 기준 SQL | GitHub `docs/erd-schema-test` schema.sql(2026-10-20) | 값은 Confluence(연령대 6구간 → V4에서 5구간, `cart_add` 포함), 제약·인덱스·FK는 schema.sql을 따른 Flyway V1 | #41(병합됨) |
| 마이그레이션 도구 | 문서에 없음 | Flyway, `src/main/resources/db/migration` | #41 |
| consumer 생성 시점 | NOT NULL(ageGroup·gender·nickname) | NOT NULL 유지, 프로필 입력 때 consumer·consumerIdentity를 함께 생성 | consumer-signup-flow · #42 |
| productImage.storageKey | "오브젝트 저장소 경로" | `product-images/{imageId}.{jpg\|png\|webp}`(기업 ID 미포함) | product-image-upload · #48 |
| productCheck 설명 | "규칙 세부는 확인 중" | 금지어 목록·매칭 규칙 확정(목록은 예시, 팀 검토 필요) | content-check · #50 |
| consumerIdentity 저장 값 | provider·providerUid | 그대로. 제공자에서 고유 ID(카카오 `id`, 네이버 `response.id`, Google `sub`)만 읽고 이메일·이름·제공자 토큰은 저장하지 않음 | oauth-social-login · #54 |
| virtualOrder.totalAmount | integer, `>= 0` | bigint(V3), `>= 0` 유지. 단가(`product.price` 등)는 integer 그대로 | 2026-10-30-virtual-order-limits.md · #72 |
| virtualOrderItem 컬럼 | `virtualOrderId`·`productId`·`quantity`·`presentedPrice`·`productName`(순서 컬럼 없음) | `"position" integer not null`(0부터, 요청 items 순서) 추가(V5), `check (>= 0)`, `unique ("virtualOrderId", "position")`. 기존 행은 주문마다 `productName, productId` 순서로 채움 → 컬럼 130개. 데이터 스키마 문서 반영 필요 | 2026-11-02-virtual-order-lookup.md · ROC-128 |
| consumer·behaviorEvent `ageGroup` 허용 값 | 6구간 `'10대','20대','30대','40대','50대','60세 이상'` | 5구간 `'10대','20대','30대','40대','50대+'`(V4). 이미 저장된 `50대`·`60세 이상`은 두 표 모두 `50대+`로 옮김(behaviorEvent는 이 마이그레이션만 예외로 고침) | 공통 ADR-027 · ROC-165 |
| product 컬럼 | `status`(listed·hidden), `listedAt`·`createdAt`·`updatedAt`(내린 시각 컬럼 없음) | `"hiddenAt" timestamptz` NULL 허용 추가(V6). 내릴 때 `updatedAt`과 같은 시각으로 채우고 진열 중이면 NULL, CHECK `(status = 'hidden') = ("hiddenAt" is not null)`. V6 전에 내린 행은 `updatedAt`으로 채움. 상품 지표의 운영 기간 끝 = 내린 상품이면 `hiddenAt`의 Asia/Seoul 날짜(지표 정의 ROC-157 3.1절) → 컬럼 131개 | 2026-11-02-product-hidden-at.md · ROC-178 |
| productRevision 컬럼 | `companyDescription` text NOT NULL(기업이 쓴 설명), `description` text NULL 허용(비면 승인 때 companyDescription) | 공통 ADR-033 [제안]대로 `"keyFeatures"` text NOT NULL 추가, `companyDescription` 삭제, `description` NOT NULL(V7). 기존 행은 description이 NULL·공백뿐이면 companyDescription으로, keyFeatures는 companyDescription으로 채움(사용자 결정). 기존 `productCheck.hits`의 field `companyDescription`은 이력으로 둠 → 컬럼 131개 그대로 | 2026-11-03-revision-key-features.md · ROC-172 |
| category·product·productRevision 전체 중량 | 컬럼 없음(가격 통계 산식은 ROC-159 댓글·ai PR #60 5절에서 제안) | V8: `category."amountUnit"` text NOT NULL DEFAULT `'g'`, CHECK `g`·`ml`(아이스크림 `50023080`만 `ml`로 update). `productRevision`·`product`에 `"totalAmount"` numeric(10,2) CHECK `> 0`, `"amountUnit"` text CHECK `g`·`ml`, 둘 다 NULL 허용이고 짝 CHECK(둘 다 NULL 또는 둘 다 NOT NULL). 기존 행은 NULL. 컬럼 131 → 136개 | 2026-11-03-product-total-amount.md · ROC-180 |

### 백엔드 API 명세서 (3440715, 초안)

| 절 | 문서 | 구현 | 근거 ADR · PR |
|---|---|---|---|
| §3 오류 상태 | 표에 없는 405·406·415 | Spring 상태 유지, 본문만 공통 형식, 오류 본문은 항상 JSON | unlisted-http-status · #39 |
| §3 Idempotency-Key | 저장 위치·길이·다른 요청 처리 없음 | 공용 표에 저장, 헤더 255바이트, 같은 키 다른 요청 409 `CONFLICT`, 재요청은 처음 응답 재생 | product-review-submit-approve · #49 |
| §3 페이지네이션 | cursor·size만, 기본 크기·정렬 미정 | 등록 건·심사 목록에만 임시 규칙(base64url 커서, 기본 20·최대 100) — 공통 규칙은 ROC-14 | product-draft-api · #47 |
| §3·§13 권한 오류 | 역할 불일치 코드 규칙 없음 | 역할 불일치 403 `FORBIDDEN`(주문·이벤트는 `CONSUMER_ONLY`), 남의 자원 `FORBIDDEN_COMPANY`·`FORBIDDEN_ORDER` | role-access-rules · #46 |
| §4 소셜 로그인 | 신규면 ageGroup·gender null인 consumer 응답 | 신규면 `signupToken`(10분)만 주고 프로필 입력 때 계정 생성 | consumer-signup-flow · jwt-auth · #42 |
| §4 `POST /consumers/oauth/{provider}` 요청·응답 | "요청 본문은 소셜 로그인 흐름이 정해지면 채움" | 본문 `{ code, redirectUri, state }`(인가 코드를 백엔드가 client secret으로 교환, `state`는 네이버만 쓰고 서버는 확인 안 함). 기존 회원 200 `{ accessToken, tokenType, consumer, isNew: false, profileComplete: true }` + refreshToken 쿠키, 신규 200 `{ signupToken, isNew: true, profileComplete: false }`. 같은 provider + providerUid만 같은 계정(다른 제공자 연결 API 없음). `redirectUri`는 `OAUTH_ALLOWED_REDIRECT_URIS`와 정확히 같아야 함 | oauth-social-login · #54 |
| §4 `POST /consumers/oauth/{provider}` 오류 | 400 `UNSUPPORTED_PROVIDER`, 403 `ACCOUNT_WITHDRAWN`, 409 `NICKNAME_TAKEN` | `UNSUPPORTED_PROVIDER`에 키 미설정 포함, 400 `INVALID_INPUT`(code·redirectUri·네이버 state 누락, 허용 안 된 redirectUri, 제공자가 거부한 인가 코드), 제공자 장애 500 `INTERNAL_ERROR`(502 코드 없음, 후보 `OAUTH_PROVIDER_FAILED`), `NICKNAME_TAKEN`은 `PUT /consumers/me/profile`로 옮김 | oauth-social-login · #54 |
| §4 `PUT /consumers/me/profile` | "연령대·성별 저장", 400 `PROFILE_REQUIRED`·`INVALID_PROFILE_VALUE` | 가입 완료 전용. `Authorization: Bearer {signupToken}`(이 경로만 signupToken 허용), 요청에 `nickname` 추가, 200 응답에 `accessToken`·`tokenType` + refreshToken 쿠키. 추가 오류: 닉네임 공백 400 `INVALID_INPUT`, 401 `UNAUTHORIZED`, 기업·운영자 403 `FORBIDDEN`, 재가입·같은 signupToken 재사용·가입한 소비자의 accessToken 409 `CONFLICT`, 409 `NICKNAME_TAKEN`. 프로필 수정은 구현 안 함 | oauth-social-login · #54 |
| §4 `PUT /consumers/me/profile` 허용 값 | `ageGroup` 10대·20대·30대·40대·50대·60세 이상(6구간, D-07) | `ageGroup` 10대·20대·30대·40대·50대+(5구간). `50대`·`60세 이상`은 400 `INVALID_PROFILE_VALUE`. 응답·이벤트의 `ageGroup`도 같은 5개 값 | 공통 ADR-027 · ROC-165 |
| §4 `GET /consumers/me` | `PUT /consumers/me/profile` 성공 응답과 같음 | 200 `{ id, nickname, ageGroup, gender, profileComplete: true }`(토큰 없음). 401 `UNAUTHORIZED`(토큰 없음·계정 없음, signupToken도 401), 403 `FORBIDDEN`(기업·운영자), 403 `ACCOUNT_WITHDRAWN` | oauth-social-login · #54 |
| §4 JWT | 만료·갱신 미정 | access 30분, refresh 14일 HttpOnly 쿠키(`Path=/api/v1/auth`), **새 경로** `POST /auth/refresh`, `POST /auth/logout` 204 + 쿠키 삭제 | jwt-auth · #43 |
| §4 가입·로그인 오류 | 일부 경우 코드 없음 | 재가입 409 `CONFLICT`, 닉네임 공백 `INVALID_INPUT`, 해시 대기 초과 429 `TOO_MANY_REQUESTS` | signup-validation-rules · jwt-auth |
| §4 기업 가입 사업자등록번호 | 숫자 10자리, 400 `INVALID_BIZ_REG_NO` | 하이픈을 뺀 숫자 10자리 + 마지막 자리 검증 숫자(가중치 1,3,7,1,3,7,1,3,5). 틀려도 같은 400 `INVALID_BIZ_REG_NO`, 메시지 "올바른 사업자등록번호(숫자 10자리)를 입력해 주세요." | signup-validation-rules · ROC-108 |
| §4 기업 가입 1단계 `POST /companies/bizno-check` | 없음(새 API) | 비회원 공개 경로. 요청 `{ name, bizRegNo }`, 200 `{ available: true, maskedBizRegNo }`(계정 만들지 않음). 가입과 같은 순서·코드로 회사명 → 형식·검증 숫자 → 중복 409 `BIZ_REG_NO_TAKEN`. 가입할 수 없으면 오류로 알리므로 `available`은 항상 true | signup-validation-rules · ROC-108 |
| §5 `GET /categories` | 응답 `{ items: [{ id, parentCategoryId, depth, name, isOpen, sortOrder, naverCategoryCode }] }`, depth 1 대분류·2 중분류·3 소분류, sortOrder 순서, "isOpen이 false면 메뉴에 '준비 중'". 같은 sortOrder·depth가 다른 행 사이의 순서, isOpen=false 행 포함 여부, 페이지네이션, naverCategoryCode NULL 처리 없음 | 3단계 전체를 평평한 목록으로, `depth` → `sortOrder` → `id` 오름차순(부모가 자식보다 먼저, 같은 부모의 자식끼리는 sortOrder → id). `isOpen = false`도 포함(표시는 화면). 페이지네이션·`nextCursor` 없음(목록 공통 규칙의 예외). 대분류 `parentCategoryId`·코드 없는 `naverCategoryCode`는 키를 빼지 않고 `null`. `name`은 저장값 그대로(표시용 이름은 ADR-032 미정). 빈 표 200 `{ items: [] }`. 비회원·가입용 토큰 401 `UNAUTHORIZED`, 소비자·기업·운영자 200(#9) | 2026-11-03-category-list-api.md · ROC-173 |
| §5 `GET /categories` — amountUnit | 항목 7개 필드(amountUnit 없음) | 항목 맨 뒤에 `amountUnit`(`g`·`ml`)을 더해 8개 필드. 등록 화면이 전체 중량 입력란 단위로 쓴다 | 2026-11-03-product-total-amount.md · ROC-180 |
| §6 수정본 저장 | 명세 밖 입력 오류 코드 없음 | 없는·세부 아닌 카테고리, 없는·다른 기업 이미지 → 400 `INVALID_INPUT` + fields | product-draft-api · #47 |
| §6 수정본 저장·상세 — keyFeatures | 요청 `companyDescription`(필수)·`description`(선택), `latestRevision.companyDescription` | 공통 ADR-033대로 요청 `{ name, categoryId, price, unitLabel, keyFeatures, keywords, description, mainProductImageId }`, 400 `REQUIRED_FIELD_MISSING` 대상 name·categoryId·price·unitLabel·keyFeatures·description·mainProductImageId(빠진 것 모두). keyFeatures·description은 앞뒤 공백 제거, 공백뿐이면 누락, 길이 상한 없음. 보낸 `companyDescription`은 무시(400 아님). 상세 `latestRevision`·운영자 심사 상세 `revision`은 `companyDescription` 대신 `keyFeatures`. 문구 검사 순서 name → keyFeatures → description → keywords[i] → unitLabel. 진열 요청 필수 재확인도 keyFeatures·description | 2026-11-03-revision-key-features.md · ROC-172 |
| §6 수정본 저장·상세·진열 요청 — totalAmount | 전체 중량 입력 없음 | 요청에 `totalAmount`(JSON 숫자, 필수) 추가. 400 `REQUIRED_FIELD_MISSING` 순서 name·categoryId·price·totalAmount·unitLabel·keyFeatures·description·mainProductImageId. 숫자 아님·0 이하·소수 셋째 자리 이상·99999999.99 초과는 가격 정수 검사와 같은 단계의 400 `INVALID_INPUT`(field `totalAmount`). `amountUnit`은 받지 않고(보내면 무시) 고른 세부 카테고리 `category.amountUnit`을 복사해 저장. 상세 `latestRevision`에 `totalAmount`(뒤쪽 0·지수 표기 없는 숫자)·`amountUnit`(13개 필드, V8 전 수정본은 null). 진열 요청 필수 재확인에 totalAmount(순서 name·totalAmount·unitLabel·keyFeatures·description·mainProductImageId), V8 전 수정본은 다시 저장해야 진열 요청 가능 | 2026-11-03-product-total-amount.md · ROC-180 |
| §7 승인 — 소개문 | `product.description` = 수정본 description, 비어 있으면 companyDescription(08) | 대체 규칙 없음(description 필수). `keyFeatures`는 product에 옮기지 않음(소비자 노출 미정) | 2026-11-03-revision-key-features.md · ROC-172 |
| §7 승인·심사 상세 — totalAmount | 승인 때 옮기는 값에 중량 없음, 심사 상세 revision 예시 없음 | 승인 때 `product.totalAmount`·`amountUnit` = 심사 대상 수정본 값. 심사 상세 `revision`에 `totalAmount`·`amountUnit`(13개 필드) | 2026-11-03-product-total-amount.md · ROC-180 |
| §6 문구 검사 | 규칙 미정 | 대상 필드·대소문자·공백 무시 매칭, `hits[{text, field, start, end}]`, 저장은 201·차단은 진열 요청 | content-check |
| §6 이미지 업로드 | 파트 이름·판정 방식 없음 | 파트 `file`, 파일 내용으로 형식 판정, `details.allowedTypes`·`maxBytes`, 비 multipart 415 | product-image-upload · #48 |
| §6 진열 요청 | 확인 순서·재요청 규칙 없음 | 404→403→헤더→재생→상태 409→`NO_REVISION`→`REQUIRED_FIELD_MISSING`→`CONTENT_CHECK_FAILED`, 반려된 등록 건 409 `CONFLICT`(승인된 등록 건은 아래 `PRODUCT_LISTED`, 반려된 등록 건 재요청은 아래 ROC-130 행) | product-review-submit-approve · content-check |
| §6 수정본 저장·진열 요청 `PRODUCT_LISTED` | 수정본 저장 409 `PRODUCT_LISTED`(범위·순서 없음), `REVIEW_PENDING`은 확인 필요, 진열 요청 오류 표에 없음 | 승인된 등록 건(상품을 내린 것 포함)은 수정본 저장 409 `PRODUCT_LISTED`(404→403→409→입력 검증), 진열 요청도 409 `PRODUCT_LISTED`(같은 키 재생이 먼저), `REVIEW_PENDING`은 넣지 않음(대기 중 저장 허용) | listed-product-edit-lock · #52 |
| §7 운영자 심사 | 상세 응답 예시 없음 | 상세 모양 정함, 없는 심사 404 `NOT_FOUND`, 재승인 409 `CONFLICT` | product-review-submit-approve · #49 |
| §7 운영자 심사 상세 `mainProductImage` | 응답 예시 없음(이미지 주소 필드 없음) | `mainProductImage: { id, mimeType, byteSize, url }`. `url`은 `POST /product-images` 201 응답 `url`과 같은 규칙(`rocket.storage.public-base-url` + "/" + storageKey), `storageKey`는 응답에 없음. 운영자 아님 403 `FORBIDDEN`, 토큰 없음 401 `UNAUTHORIZED`(기존과 같음) | product-review-submit-approve · ROC-175 |
| §7 심사 상태별 건수 `GET /operator/product-reviews/counts` | 없음(새 API) | 200 `{ pending, approved, rejected }`(없는 상태도 0). 목록과 같은 기준(`productReview.status`, 같은 조인)이라 상태별 건수 = 목록 `status` 필터 결과 수. 쿼리 파라미터 없음. 401 `UNAUTHORIZED`, 소비자·기업 403 `FORBIDDEN`(`/operator/**`). `/counts`는 `/{productReviewId}`보다 먼저 골라짐 | 2026-11-03-product-review-counts.md · ROC-176 |
| §7 반려 `POST /operator/product-reviews/{productReviewId}/reject` | 사유 필수 400 `REASON_REQUIRED`, 이미 처리된 심사 409 `REVIEW_ALREADY_DECIDED`. 사유 길이·공백 처리, 없는 심사·다른 역할 오류 없음 | 사유는 앞뒤 공백을 지워 저장, 공백뿐이면 `REASON_REQUIRED`, 지운 뒤 500자(코드 포인트) 초과면 400 `INVALID_INPUT`(`details.fields` reason). 없는 심사 404 `NOT_FOUND`, 운영자 아님 403 `FORBIDDEN`(승인과 같음). 확인 순서 403 → 사유 → 404 → 409 `REVIEW_ALREADY_DECIDED` → 등록 건이 pending 아니거나 진열 상품이 있으면 409 `CONFLICT` | product-review-reject-resubmit · ROC-130 |
| §6 진열 요청 — 반려 뒤 재요청 | 재요청 전용 API 없음, submit 조건(필수 정보·최신 검사 pass·대기 없음)만 | 기존 submit으로 재요청. 반려된 심사의 대상 수정본 이후에 저장한 수정본이 최신이면(심사 대기 중 저장 포함) 나머지 조건을 그대로 보고, 반려된 심사의 대상 수정본이 아직 최신이면(가장 최근 심사의 수정본 = 최신 수정본) 409 `CONFLICT`. 재요청은 새 `Idempotency-Key`가 필요(반려 전 첫 요청의 키는 처음 201 본문을 재생) | product-review-reject-resubmit · ROC-130 |
| §7 상품 내리기 `PATCH /company/products/{productId}` | 요청 `{ status: "hidden" }`, 200 `{ id, name, price, status, listedAt, productDraftId }`, 400 `INVALID_STATUS`(hidden 외의 값), 403 `FORBIDDEN_COMPANY`. 없는 상품·확인 순서·이미 내린 상품·본문 없음 없음 | 없는 상품 404 `PRODUCT_NOT_FOUND`. 확인 순서 403 `FORBIDDEN`(기업 아님) → 404 → 403 `FORBIDDEN_COMPANY`(기존 상품 포함) → 400 `INVALID_STATUS`(본문 없음·`status` 없음·문자열 아님·`listed` 포함, 메시지 "상품은 내리기(hidden)만 할 수 있습니다."). 본문이 있는데 `Content-Type`이 없거나 JSON이 아니면 컨트롤러 전에 415 `UNSUPPORTED_MEDIA_TYPE`(404·403보다 먼저). 이미 내린 상품은 바꾸지 않고 200(멱등). 재진열 없음. `GET /company/products`는 만들지 않음 | product-hide · ROC-131 |
| §9 행동 이벤트 — 내린 상품 | 내린 상품의 이벤트 처리 없음(FR-048 "이후 행동 이벤트가 수집되지 않는다") | 내린(hidden) 상품을 가리키는 이벤트는 없는 상품과 같이 400 `INVALID_EVENT` + `details.eventIds`, 묶음 전체를 저장하지 않음. 이미 저장된 id는 상품 확인보다 중복 판정이 먼저라 내린 뒤 다시 보내도 202 duplicates(공통 ADR-026 결정 1), 400 `details.eventIds`에는 새 id만. 내리기 전 이벤트·주문은 그대로 | product-hide · event-duplicate-before-product-check · ROC-131 |
| §8 `GET /products` categoryId·keyword | 조회 조건 `categoryId`·`keyword`. "키워드 검색은 `product.keywords`로 합니다(08)." 하위 카테고리 포함 여부·keyword 길이 상한 없음 | `categoryId`는 그 카테고리와 모든 하위 카테고리의 상품(대분류·중분류로 조회하면 아래 세부 카테고리 상품 모두, 없는 카테고리는 빈 목록). `keyword`는 상품명(`product.name`) **또는** `keywords` 원소 부분 일치로 명세보다 넓힘(대소문자 무시, `%`·`_`·`\` 글자 그대로, 앞뒤 공백 제거·빈 값이면 필터 없음). 공백을 지운 뒤 50자(코드 포인트) 초과면 400 `INVALID_INPUT`(`details.fields`에 `keyword`, 다른 항목과 함께) | 2026-11-02-shopping-search.md · ROC-125 |
| §8 `POST /virtual-orders` items·totalAmount | `items` 상한 없음, `totalAmount` 타입·범위 없음(예시 4500) | `items` 최대 50개(51개 이상이면 400 `INVALID_INPUT`, `details.fields`에 `items`), `totalAmount`는 int 범위를 넘을 수 있음(long) | 2026-10-30-virtual-order-limits.md · #72 |
| §8 `POST /virtual-orders` Idempotency-Key·구매 불가 상품 | 같은 키 재요청은 기존 결과. 헤더 필수 여부·같은 키 다른 본문·검사 순서 없음, `PRODUCT_NOT_LISTED` details 없음 | 헤더 필수(없음·빈 값·255바이트 초과 400 `INVALID_INPUT`, fields `Idempotency-Key`), 같은 키·같은 본문은 주문 스냅샷으로 처음 201 재생(상품을 내린 뒤에도, 이벤트 새로 없음), 같은 키·다른 본문 409 `CONFLICT`, 요청 해시는 정규화한 본문, 업무 오류로 실패한 키는 기록이 롤백되어 고친 본문으로 다시 보내면 201, 다른 키 같은 본문은 새 주문(반복 구매). `PRODUCT_NOT_LISTED` `details.productIds`(요청 순서, 없는·내린 상품 모두). 검사 순서 역할 → 소비자 상태 → 헤더 → 재생 → `INVALID_INPUT` → `INVALID_QUANTITY` → `PRODUCT_NOT_LISTED` | 2026-11-02-virtual-order-idempotency.md · ROC-126 |
| §8 `GET /virtual-orders`·`GET /virtual-orders/{virtualOrderId}` | 본인 주문만, 응답 항목은 POST 성공 응답과 같음, 목록은 `cursor`·`size`. 403 `FORBIDDEN_ORDER`, 404 `ORDER_NOT_FOUND`. 확인 순서·정렬·크기·항목 순서·형식 틀린 ID·탈퇴 소비자 없음 | 상세 확인 순서 역할 403 `CONSUMER_ONLY` → 소비자 상태(401·탈퇴 403 `ACCOUNT_WITHDRAWN`) → 형식 틀린 ID 400 `INVALID_INPUT`(fields `virtualOrderId`) → 404 `ORDER_NOT_FOUND` → 403 `FORBIDDEN_ORDER`(본문에 주문 내용 없음). 목록은 `createdAt`·`id` 내림차순, `size` 기본 20(1~100), base64url 커서, 틀린 `cursor`·`size`는 400 `INVALID_INPUT`(fields에 모두). 항목은 `position` 순서(POST·재생·조회 모두 요청 순서). 데이터 스키마 `virtualOrderItem.position` 추가(위 데이터 스키마 행). 명세 반영 필요 | 2026-11-02-virtual-order-lookup.md · ROC-128 |
| §10 `GET /company/products/{productId}/metrics` | 응답 `range`·`collection`·`core`·`conversionRate`·`trend`·`segments`(`basis` 예 "로그인한 소비자의 상세 조회·가상 구매"), 400 `INVALID_RANGE`(기간이 잘못됨), 403 `FORBIDDEN_COMPANY`(다른 기업의 상품, AC-10), 빈 상태는 "수집된 이벤트가 없으면 core가 모두 0". 없는 상품 404·확인 순서·조회자 0명일 때 `conversionRate` 값·반올림·`from`·`to` 기본값·필수 여부(§14 미정)·양 끝 포함·운영 기간 밖 요청·`unit` 오류 없음 | 이번에는 `productId`·`range{from,to,unit,timezone}`·`collection{listedAt,basis}`·`core{views,purchases,uniqueViewers,uniqueBuyers}`·`conversionRate`(ROC-134. `trend`·`segments`·`smallSample`은 ROC-135~137에서 더함, 아래 행). 확인 순서 401 → 403 `FORBIDDEN`(기업 아님) → 형식 틀린 productId 400 `INVALID_INPUT` → 없는 상품 404 `PRODUCT_NOT_FOUND` → 403 `FORBIDDEN_COMPANY`(기존 상품 포함) → 400 `INVALID_RANGE` → `unit`이 day·week가 아니면 400 `INVALID_INPUT`(fields unit). 내린 상품도 조회. `conversionRate`는 0~1, 소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거, 고유 조회자 0이면 `null`. `from`·`to`는 `YYYY-MM-DD`(KST, 양 끝 포함), 생략한 쪽은 운영 기간(진열일 ~ 오늘, 내린 상품은 내린 날 = `hiddenAt`의 KST 날짜, 단 오늘을 넘지 않음. ROC-178)으로 채움, 채운 뒤 `from > to`면 400 `INVALID_RANGE`(`details.fields`), 운영 기간과 겹치는 부분만 세고 `range`에 그 기간, 겹치지 않으면 200 core 0·`null`·`range`는 요청 기간. `INVALID_RANGE` 메시지 정함. 지표 정의 ROC-157 초안(ai PR #57) 기준 | 2026-11-02-dashboard-core-metrics.md · ROC-134, 운영 기간 끝 2026-11-02-product-hidden-at.md · ROC-178 |
| §10 `GET /company/products/{productId}/metrics` — `trend` | "`trend` | 일 또는 주마다 조회 수·구매 수·고유 조회자 수·고유 구매자 수·전환율. 주는 월요일 시작일로 표시". 응답 예에 `days` 없음. 칸의 산식(구매를 어느 칸에 귀속하는지), 주 중간에 걸친 기간, 빈 날, 데이터 없음일 때의 모양 없음 | 칸 필드 `period`·`days`·`views`·`purchases`·`uniqueViewers`·`uniqueBuyers`·`conversionRate`, 날짜 오름차순(ROC-157 초안 7절). `period`는 일 단위 그 날짜, 주 단위 그 주 월요일(Asia/Seoul, 기간이 주 중간에 시작해도 월요일). `days`(새 필드)는 그 칸에서 센 날 수(일 1, 주 1~7). `views`·`purchases`는 칸 안 행 수(구매한 날짜 기준). 추이의 `uniqueBuyers`는 `core`와 뜻이 다른 "전환한 조회자" = 칸의 고유 조회자 중 칸 안 첫 조회 시각 이상·+7일(168시간) 미만에 구매한 소비자(구매는 칸·기간 밖이어도 됨, 칸마다 따로 판단). 전환 기간은 설정 `rocket.dashboard.trend-conversion-window`(기본 7d). `conversionRate`는 core와 같은 반올림, 고유 조회자 0이면 `null`. 데이터가 있으면 기간의 모든 날(주)을 0 칸으로 채우고, 데이터 없음(기간 안 조회·구매 0건)·운영 기간과 겹치지 않으면 `[]`. ROC-157 초안 3.3·3.4·5.3절 기준 | 2026-11-02-dashboard-trend.md · ROC-135 |
| §10 `GET /company/products/{productId}/metrics` — `segments` | 응답 예 `segments: { ageGroup: [{ group, uniqueViewers, uniqueBuyers, rate, smallSample }], gender: [...], ageGroupGender: [...] }`. 산식, 칸 수·순서, 조회자 0인 칸, 데이터 없음일 때의 모양 없음. §4 연령대는 6구간(10대·20대·30대·40대·50대·60세 이상) | `segments` 객체(세 배열), 칸 필드 `group`·`uniqueViewers`·`uniqueBuyers`·`rate` 네 개. 칸마다 `smallSample`은 ROC-137에서 더함(아래 소표본 행). 산식은 core와 같음: 기간 안 그 고객군 값으로 기록된 `product_view`·`virtual_purchase`의 고유 소비자 수, `rate` = 고유 구매자 ÷ 고유 조회자(core와 같은 반올림, 고유 조회자 0이면 `null`, 추이의 7일 귀속과 무관). 고객군은 이벤트 행의 `ageGroup`·`gender`(기록 시점 값, `consumer` 조인 없음, 프로필이 바뀐 소비자는 두 고객군에 셀 수 있음). 칸은 연령대 5(10대·20대·30대·40대·50대+, ADR-027 5구간)·성별 2(여·남)·연령대×성별 10(연령대 우선, 이름 `{연령대}·{성별}`, U+00B7) 고정 순서, 조회자 0인 칸도 포함(`uniqueViewers` 0·`rate` `null`). 데이터 없음(기간 안 조회·구매 0건)·운영 기간과 겹치지 않으면 `{ "ageGroup": [], "gender": [], "ageGroupGender": [] }`(객체 유지, 세 배열만 빔). §4의 6구간 표기도 5구간으로 고쳐야 함. ROC-157 초안 1·2·4·5.3·7절 기준 | 2026-11-02-dashboard-segments.md · ROC-136 |
| §10 `GET /company/products/{productId}/metrics` — `smallSample` | 응답 예에는 고객군 칸의 `smallSample`만 있음. 기준(BR-009·§13 "30명 미만" 제안)을 설정으로 둘지, 정확히 30명일 때, 데이터 없음일 때의 값 없음 | `core.smallSample`·`trend[].smallSample`·`segments.*[].smallSample`(boolean, 각 객체의 마지막 필드). 그 대상의 고유 조회자 < 설정 `rocket.dashboard.small-sample-viewers`(기본 30, 1 미만이면 기동 안 함)이면 `true`, 30명은 `false`, 조회 수는 보지 않음. 조회자 0명 칸·데이터 없음의 core는 `true`. 데이터 없음 응답 모양(core 0·`conversionRate` null·`trend` []·`segments` 세 배열 빔)은 그대로. ROC-157 초안 4·5.1·5.3·7절 기준 | 2026-11-02-dashboard-small-sample.md · ROC-137 |
| §14 결정 필요 | JWT·소셜 로그인 흐름·페이지네이션 등 | 위 항목으로 정함(페이지네이션은 임시) | 위 ADR들 |

### 공통 ADR (4390926)
- ADR-008: 만료 시간·갱신 방식이 정해졌다(jwt-auth). 소셜 로그인도 서버 세션 없이 인가 코드 전달 + JWT로 맞췄다(oauth-social-login).
- ADR-009: 소셜 로그인 리다이렉트 흐름(인가 코드 전달, 프론트가 state 확인)과 계정 연결 범위(같은 제공자만)가 정해졌다(oauth-social-login).
- ADR-018: 제공자 키는 환경변수(`KAKAO_*`·`NAVER_*`·`GOOGLE_*`, `OAUTH_ALLOWED_REDIRECT_URIS`)로 받고, 제공자 응답에서는 고유 ID만 읽는다(oauth-social-login).
- ADR-011: 405·406·415 처리와 새 오류 코드들(모두 제안 이름)이 생겼다. 공통 오류 코드 목록은 ROC-14에서 확정한다.
- ADR-020: 형식 판정 방식·storageKey·저장소 추상화가 정해졌다(product-image-upload).
- ADR-026: 결정 1(이미 저장된 id는 내용을 비교하지 않고 `duplicates`)에 맞춰, 내린 상품을 가리켜도 이미 저장된 id는 상품 확인보다 먼저 중복으로 처리하게 고쳤다(event-duplicate-before-product-check, ROC-131). 결정 4의 오류 `details`는 `eventIds`만인데, backend는 id를 읽을 수 없는 이벤트의 묶음 안 위치를 `eventIndexes`(0부터)로 더 담는다.
- ADR-027(제안): 연령대 5구간(`50대+`)을 구현했다. 미정이던 기존 데이터 처리(consumer·behaviorEvent 모두 `50대+`로 옮김)와 담당 Jira(ROC-165)를 정했다.
- ADR-016·ADR-039: 소표본(고유 조회자 30명 미만)은 서버가 판정하고, 고른 기간(운영 기간과 겹친 부분)의 고유 조회자로 판정한다. core·trend 칸·segments 칸 모두 `smallSample`을 주고 기준값은 설정 `rocket.dashboard.small-sample-viewers`(기본 30)다(dashboard-small-sample · ROC-137).
- ADR-033(제안): 수정본 핵심 특징 `keyFeatures`를 구현했다(ROC-172). 미정이던 keyFeatures 형식(문자열 하나, 프론트 ROC-43과 같음)과 기존 데이터 처리(V7에서 companyDescription으로 채움)를 정했다(2026-11-03-revision-key-features).

## 고려한 대안
- Confluence 원문을 직접 고침: 팀이 보는 문서가 리뷰 전에 바뀌어 고르지 않았다.
- Confluence에 변경 제안 페이지를 만듦: 저장소 ADR로 남기기로 해서 고르지 않았다.

## 영향
- 바뀌는 것: 없음(기록만). 코드·동작은 각 Task PR에 있다.
- 수정해야 할 문서: 위 표의 Confluence 데이터 스키마·백엔드 API 명세서·공통 ADR 해당 절. 명세 담당자나 ROC-14에서 옮긴다.
- 후속 작업: ROC-14(공통 오류 코드·페이지네이션, 제공자 장애 502 코드), frontend 연동(쿠키 credentials, `error.code` 분기, 가입 흐름, `/oauth/callback/{provider}` 화면과 state 확인), 배포(제공자 앱에 운영 Redirect URI 등록, Google·네이버 앱 정식 전환).

## 확인 필요
- 이 목록을 Confluence에 옮길 담당자와 시점.
- 다른 파트에도 영향이 있는 결정(가입 흐름, 소셜 로그인 흐름, JWT, Idempotency-Key, 권한 오류 코드)을 Confluence 공통 ADR로 올릴지.
