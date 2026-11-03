# 진열 요청·운영자 승인 최소 API와 멱등 요청 기록(idempotencyRecord)

- 상태: 확정(일부 대체됨 → 2026-10-29-content-check.md: 진열 요청 확인 순서·조건 / 2026-10-29-listed-product-edit-lock.md: 승인된 등록 건 재요청 409 PRODUCT_LISTED / 2026-11-03-revision-key-features.md: 승인 소개문 규칙·심사 상세 revision 필드 / 2026-11-02-product-review-reject-resubmit.md: 반려된 등록 건 재요청 / 2026-11-03-product-total-amount.md: 승인 때 totalAmount·amountUnit 복사·진열 요청 재확인에 totalAmount·심사 상세 revision 필드 13개)
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-114(후속 ROC-129·ROC-130·ROC-132·ROC-111·ROC-121·ROC-14·ROC-175), Confluence 백엔드 API 명세서 §3·§6·§7 · 데이터 스키마 product·productDraft·productReview · 공통 ADR-004·ADR-005·ADR-006·ADR-009·ADR-012 · BR-002·BR-003·BR-018 · FR-018 · AC-06·AC-07·AC-08, `2026-10-29-product-draft-api.md`, `2026-10-29-role-access-rules.md`

## 배경
에픽 07-02는 "승인된 상품만 브랜드명 없이 공개"이고, ROC-114는 기업의 진열 요청(`POST /product-drafts/{productDraftId}/submit`)과 운영자의 승인(`POST /operator/product-reviews/{productReviewId}/approve`)을 만든다. 완료 기준은 "승인되지 않은 상품은 공개되지 않는다"이다.
ADR-012는 진열 요청과 가상 주문이 `Idempotency-Key` 헤더를 받고 같은 키로 다시 요청하면 기존 결과를 돌려준다고 정했지만, 키를 어디에 얼마나 저장할지, 같은 키로 다른 요청이 오면 어떻게 할지는 정하지 않았다.
API 명세서 §7은 운영자 목록의 항목 모양과 승인 응답·진열 상품 생성 규칙을 정했지만, 상세 응답 예시와 오류 표가 없고, 없는 심사·승인된 등록 건 재요청 같은 경우를 정하지 않았다.

## 결정

### 이번 범위
- 만든 것: 진열 요청, 운영자 심사 목록·상세·승인, 멱등 요청 기록(V2 마이그레이션 + `common.idempotency.IdempotencyService`).
- 뒤로 미룬 것
  - 진열 요청 조건 중 "최신 수정본의 최신 문구 검사가 pass"(AC-06, 400 `CONTENT_CHECK_FAILED`)는 문구 검사 Task(ROC-129)에서 붙인다. **지금은 검사하지 않는다**(`ProductReviewService.createPendingReview` 주석). 필수 정보·대표 이미지는 수정본 저장 때 이미 강제된다(`2026-10-29-product-draft-api.md`).
  - 반려 API와 반려된 등록 건의 재요청은 ROC-130에서 연다.
    - ROC-130에서 구현: `docs/adr/2026-11-02-product-review-reject-resubmit.md`
  - 심사 대기·진열 중 수정본 저장 차단(`REVIEW_PENDING`·`PRODUCT_LISTED`)은 ROC-132. 그 전까지는 진열 요청 뒤에도 수정본이 저장될 수 있으므로, 승인은 언제나 **심사 대상 수정본**(`productReview.productRevisionId`)의 값으로 진열한다(등록 건의 최신 수정본이 아님).
  - 공개 상품 목록·상세(`GET /products`, ROC-111)는 이번에 만들지 않는다.
  - 이미지 업로드·이미지 URL은 ROC-121.
    - 상세 `mainProductImage.url`은 ROC-175에서 더함(아래 「운영자 심사 상세」).

### 진열 요청 `POST /api/v1/product-drafts/{productDraftId}/submit` (기업)
- 헤더 `Idempotency-Key` 필수(아래 「멱등 요청 기록」). 요청 본문은 없다(보내도 쓰지 않는다).
- 확인 순서(앞에서 걸린 하나만 응답)
  1. 등록 건 없음 404 `DRAFT_NOT_FOUND` → 다른 기업 403 `FORBIDDEN_COMPANY`(응답에 그 등록 건 데이터 없음). 헤더가 없어도 이 둘이 먼저다. 헤더 검사가 먼저면 다른 기업 등록 건이 있는지 400/404 차이로 드러난다.
  2. 헤더 없음·공백뿐·255자(= 헤더 값 255바이트) 초과·방화벽이 거부하는 문자(UTF-8 한글 등) 400 `INVALID_INPUT`, `details.fields` = `[{ "field": "Idempotency-Key", "reason": ... }]`.
  3. 같은 계정·종류·키의 기록이 있으면: 요청 해시가 같으면 처음 결과를 재생(아래), 다르면 409 `CONFLICT`(details 없음).
  4. 상태 조건: 등록 건이 `pending`이면 409 `REVIEW_ALREADY_PENDING`, `approved`이면 409 `CONFLICT`(진열 중이라 다시 요청할 수 없음, BR-018), `rejected`이면 409 `CONFLICT`(재요청은 ROC-130에서 연다).
  5. 저장된 수정본이 없으면 400 `NO_REVISION`.
- 성공: `productReview`(status `pending`, `productRevisionId` = 등록 건의 최신 수정본, `submittedAt` = 지금)를 만들고, 등록 건 `status` = `pending`, `updatedAt` = `submittedAt`으로 바꾼다. 201 `{ productReviewId, productDraftId, status: "pending", message: "운영자 승인 후 장보기에 진열됩니다." }`(명세 그대로 4개 필드).
- 동시성: 등록 건 행을 `SELECT … FOR UPDATE`로 잠근 뒤 확인한다. 같은 등록 건의 요청은 줄을 서고, 뒤의 요청은 앞의 요청이 커밋한 상태(pending)를 보고 409가 된다. 부분 유일 인덱스 `productReviewOnePending`이 마지막 방어선이고, 걸리면 409 `REVIEW_ALREADY_PENDING`으로 바꾼다.
- 같은 키 재요청의 응답: **처음과 같은 201과 같은 본문**이다(`status`는 언제나 `pending`). 그 사이 심사가 끝났어도 재생 응답은 바꾸지 않는다. "같은 키 → 같은 결과"(ADR-012)를 그대로 지키고, 재시도한 클라이언트가 처음 응답을 못 받은 경우와 받은 경우를 구분할 필요가 없게 하기 위해서다. 현재 상태는 등록 건 상세(`reviews`)로 본다. 재생은 상태 조건보다 먼저라, 승인된 등록 건이라도 같은 키 재요청은 201이다.
- 시각은 DB `clock_timestamp()`(등록 건 API와 같은 시계).

### 멱등 요청 기록 — V2 마이그레이션 `"idempotencyRecord"`
- 진열 요청과 가상 주문(팀원 담당)이 같이 쓰는 공용 표다. 이름은 ADR-004(camelCase·단수형), 기본 키는 ADR-005, 값 목록은 ADR-006(text + CHECK)을 따른다.

  | 컬럼 | 타입 | 내용 |
  |---|---|---|
  | `id` | uuid PK default gen_random_uuid() | 기록 ID |
  | `accountId` | uuid not null | 토큰의 계정 ID |
  | `accountRole` | text not null, check in ('consumer','company','operator') | 토큰의 역할 |
  | `requestType` | text not null, check in ('product_submit','virtual_order') | 요청 종류 |
  | `idempotencyKey` | text not null, check `char_length` 1~255 | 헤더 값(그대로) |
  | `requestHash` | text not null | 요청 대상·본문의 SHA-256 hex |
  | `resourceId` | uuid not null | 처음 요청이 만든 자원(진열 요청은 productReview.id, 가상 주문은 virtualOrder.id) |
  | `createdAt` | timestamptz default now() not null | 처음 처리한 시각 |

  - `unique ("accountId", "requestType", "idempotencyKey")`(제약 이름 `idempotencyRecord_accountId_requestType_idempotencyKey_key`). 키는 계정마다 따로라, 다른 기업이 같은 키를 써도 서로 영향이 없다.
  - `resourceId`는 종류마다 다른 표를 가리켜(다형) 외래 키를 두지 않는다. 그래서 관계 수는 25개 그대로다.
  - 제안 컬럼에서 바꾼 것: `idempotencyKey`에 `char_length` 1~255 CHECK를 더했다. 서버 검사(255자 초과 400)와 같은 상한을 DB에도 둬 다른 경로(가상 주문 등)에서 검사를 빠뜨려도 긴 키가 쌓이지 않게 한다.
- `common.idempotency.IdempotencyService`
  - `header(request)` + `requireKey(Supplier)`: 컨트롤러는 `@RequestHeader`로 받지 않고 헤더 공급자를 서비스에 넘겨, 소유 확인 뒤에 읽는다. 없음·공백뿐·255자 초과면 400 `INVALID_INPUT`(fields `Idempotency-Key`). Spring Security 방화벽(StrictHttpFirewall)이 값을 거부하면(제어 문자) 같은 400으로 바꾼다. `@RequestHeader`로 받으면 이 거부가 500으로 나가고 소유 확인보다 먼저였다(임의 포트 테스트로 발견, 이번에 고침).
  - 실제 Tomcat에서 확인한 키 값(`SubmitIdempotencyKeyHttpTests`): **앞뒤 공백·탭은 서버 앞단(Tomcat)에서 잘린다**(`" abc "`와 `"abc"`는 같은 키). 헤더 바이트는 한 바이트당 한 글자(ISO-8859-1)로 읽혀서 **255자 상한은 헤더 값 255바이트**다. UTF-8 한글은 C1 제어 문자(U+0080~U+009F)가 섞여 방화벽이 거부하므로 400이고, 통과하는 비ASCII(UTF-8 `é` → `Ã©`)는 다른 글자로 저장된다. 서버는 값을 바꾸지 않고, 클라이언트는 ASCII 키(예: `submit-{uuid}`)를 쓴다. 허용 문자를 더 좁히는 규칙은 문서에 없어 두지 않았다.
  - `hash(parts...)`: 줄바꿈으로 이은 문자열의 SHA-256 hex. 진열 요청은 `POST`, 경로 템플릿, 등록 건 ID를 넣는다(본문 없음). 가상 주문은 정규화한 본문을 넣는다.
  - **잠금 순서 규칙: 업무 행 잠금은 `execute` 전에 잡고, action 안에서는 기존 행을 새로 잠그지 않는다**(`SELECT … FOR UPDATE`, 다른 요청이 고칠 수 있는 행의 UPDATE). 새 행 INSERT와 이미 잠근 행의 UPDATE는 괜찮다. 진열 요청의 실제 순서(등록 건 행 잠금 → 소유 확인 → 헤더 → `execute` 안에서 상태 검사·심사 INSERT·등록 건 UPDATE)와 같다. action 안에서 행을 잠그면, 그 행을 먼저 잡은 채 같은 키의 advisory lock을 기다리는 요청과 서로 기다려 교착이 된다.
  - `execute(account, type, key, requestHash, action)`: **호출한 쪽의 트랜잭션 안에서만**(`Propagation.MANDATORY`) 부른다. 같은 키의 기록이 있으면 작업을 실행하지 않고 저장된 `resourceId`를 돌려준다(`replayed=true`). 해시가 다르면 409 `CONFLICT`. 없으면 작업을 실행하고 같은 트랜잭션에서 기록한다. 작업이 업무 오류로 실패하면 기록도 롤백되어, 같은 키로 다시 보내면 다시 실행한다(예: `NO_REVISION` 뒤 수정본을 저장하고 같은 키로 재요청하면 성공).
  - 동시에 같은 키로 들어온 요청: 트랜잭션 단위 advisory lock(`pg_advisory_xact_lock(hashtextextended(accountId‖requestType‖key, 0))`)으로 줄 세운다. 뒤의 요청은 앞의 요청이 커밋한 뒤 기록을 읽어 재생하므로 작업이 두 번 실행되지 않는다. 자연스러운 잠금 대상이 없는 가상 주문에도 그대로 통한다. UNIQUE 제약은 마지막 방어선이고, 걸리면 409 `CONFLICT`로 거부한다. 업무 행 잠금 없는 작업으로 같은 키를 동시에 8번 실행해도 작업이 한 번만 도는 것을 `IdempotencyServiceTests`로 확인했다(잠금을 빼면 실패한다).
  - 유효 기간: 문서에 없어 **만료·삭제하지 않는다**(아래 확인 필요).

### 운영자 심사 목록 `GET /api/v1/operator/product-reviews` (운영자)
- 조회 조건 `status`(pending·approved·rejected), `companyId`(uuid), `cursor`, `size`. 빈 문자열은 생략과 같다. 틀린 값은 400 `INVALID_INPUT`이고 틀린 항목을 모두 `details.fields`에 담는다.
- 응답 `{ items: [ { id, company: { id, name }, productName, status, submittedAt } ], nextCursor }`. `productName`은 심사 대상 수정본의 상품명이다. 회사명은 운영자 화면에만 보인다(08). 사업자등록번호는 싣지 않는다.
- 페이지네이션은 등록 건 목록의 임시 규칙을 그대로 쓴다(`2026-10-29-product-draft-api.md`): `submittedAt` 내림차순, 같으면 `id` 내림차순, `size` 기본 20·1~100, 커서는 마지막 항목의 (시각, id)를 base64url(패딩 없음) JSON으로 감싼 불투명 문자열. 커서 클래스는 공통화하지 않고 `ProductDraftCursor`를 그대로 재사용한다(JSON의 `updatedAt` 자리에 `submittedAt`). 공통 형식은 ROC-14에서 정한다.

### 운영자 심사 상세 `GET /api/v1/operator/product-reviews/{productReviewId}` (운영자)
- 명세(§7)에 응답 예시가 없어 다음 모양으로 정했다.
  ```json
  {
    "id": "…", "status": "pending", "submittedAt": "…Z", "reviewedAt": null, "reason": null,
    "company": { "id": "…", "name": "가온식품" },
    "productDraftId": "…",
    "revision": { "id", "revisionNo", "name", "categoryId", "price", "unitLabel", "keyFeatures", "keywords", "description", "mainProductImageId", "createdAt" },
    "mainProductImage": { "id": "…", "mimeType": "image/png", "byteSize": 1024, "url": "https://…/product-images/….png" },
    "latestProductCheck": { "result", "hits", "checkedAt" } | null,
    "history": [ { "id", "status", "reason", "submittedAt", "reviewedAt" } ]
  }
  ```
  - `revision`은 **심사 대상 수정본** 전체(등록 건 상세의 `latestRevision`과 같은 11개 필드).
  - `mainProductImage`에는 처음에 URL을 넣지 않았고(저장소 URL 규칙은 이미지 업로드 ROC-121이 정함), ROC-175에서 `url`을 더했다. 값은 업로드 응답(`POST /product-images` 201)의 `url`과 같은 규칙(`rocket.storage.public-base-url` + "/" + storageKey)이고, 저장소 구현의 `ImageStorage.publicUrl`을 그대로 쓴다(장보기 `imageUrl`과 같음). 주소는 DB에 두지 않고 응답할 때 만든다. `storageKey` 자체는 응답에 넣지 않는다. 메타데이터는 계속 JDBC로 필요한 컬럼만 읽는다.
  - `latestProductCheck`는 심사 대상 수정본의 가장 최근 검사(checkedAt 내림차순), 없으면 `null`.
  - `history`는 이 등록 건의 **이전 심사**, 즉 이 심사보다 먼저 제출된 심사(`submittedAt`이 이르거나, 같으면 id가 작은 것)를 submittedAt 내림차순(같으면 id 내림차순)으로, 없으면 `[]`. 오래된 심사의 상세에서 그 뒤에 제출된 심사는 보이지 않는다.
- 없는 심사는 404 `NOT_FOUND`(명세 오류 표에 코드가 없어 공통 코드).

### 승인 `POST /api/v1/operator/product-reviews/{productReviewId}/approve` (운영자)
- 확인 순서: 없는 심사 404 `NOT_FOUND` → 대기 중(pending)이 아니면 409 `REVIEW_ALREADY_DECIDED` → 등록 건이 `pending`이 아니거나 이미 진열 상품(`productId`)이 있으면 409 `CONFLICT`.
  - 대기 중인 심사의 등록 건은 정상 흐름에서 언제나 `pending`이다. 직접 수정 등으로 어긋난 데이터로 진열하지 않게 막는 방어 검사다.
  - "첫 승인"만 다룬다. 이미 진열 상품이 있는 등록 건의 재승인은 지금 흐름(승인된 등록 건은 다시 진열 요청할 수 없음)에서는 생기지 않아 409로 막았다.
- 진열 상품(`product`) 생성 — 심사 대상 수정본의 값을 옮긴다.
  - `productType` = `upcoming`, `status` = `listed`, `listedAt` = `createdAt` = `updatedAt` = 지금(반응 수집 시작일).
  - `categoryId`·`name`·`price`·`unitLabel`·`keywords`·`mainProductImageId`·`description`은 수정본에서 그대로 옮긴다. 수정본 `keyFeatures`는 옮기지 않는다. (ROC-172 전에는 `description`이 비어 있으면 `companyDescription`을 썼다. 지금은 `description`이 필수라 대체 규칙이 없고, 위 운영자 상세 `revision`도 `companyDescription` 대신 `keyFeatures`를 준다 → `2026-11-03-revision-key-features.md`)
  - `companyId` = 등록 건의 기업, `publishedProductRevisionId` = 심사 대상 수정본.
  - **회사명·사업자등록번호는 옮기지 않는다.** `product` 표에는 브랜드·회사명 컬럼이 없다(BR-003).
- 심사 `status` = `approved`, `operatorId` = 토큰의 운영자, `reviewedAt` = 지금. 등록 건 `status` = `approved`, `productId` = 새 상품, `updatedAt` = 지금.
- 응답 200 `{ productReviewId, status: "approved", productDraftStatus: "approved", productId, listedAt }`(명세 그대로).
- 동시성: 심사 행을 `SELECT … FOR UPDATE`로 잠근 뒤 등록 건 행을 잠근다. 같은 심사를 동시에 승인하면 하나만 성공하고 나머지는 앞의 승인이 바꾼 행을 읽어 409 `REVIEW_ALREADY_DECIDED`다. `productDraft.productId` UNIQUE가 마지막 방어선이다.
- 진열 요청은 등록 건만 잠그고 심사 행을 잠그지 않아, 두 흐름의 잠금 순서가 엇갈리지 않는다.

### "승인된 상품만 브랜드명 없이 공개" (ROC-111 담당자용 규칙)
- 테스트 상품의 `product` 행은 운영자 승인 때만 생긴다. 승인 전 등록 건에는 `product` 행이 없다(AC-07, BR-002).
- **공개 상품 API(`GET /products`, `GET /products/{id}`, ROC-111)는 `product.status = 'listed'`인 상품만 돌려주고, 소비자 응답에 `companyId`·회사명을 넣지 않는다**(BR-003, FR-018). 기업·사업자 정보는 `company` 표에만 있고 `product`에는 없다.

### 오류 코드 추가(`ErrorCode`, 공통 코드 뒤)
- `NO_REVISION`(400) "저장된 수정본이 없습니다. 상품 정보를 먼저 저장해 주세요."
- `REVIEW_ALREADY_PENDING`(409) "이미 심사 대기 중인 진열 요청이 있습니다."
- `REVIEW_ALREADY_DECIDED`(409) "이미 심사가 끝난 진열 요청입니다."
- 이름은 명세 그대로, 메시지는 명세에 없어 정했다. 명세 오류 표에 없는 경우(같은 키 다른 요청, 승인·반려된 등록 건 재요청, 재승인)는 새 코드 없이 공통 409 `CONFLICT`, 없는 심사는 공통 404 `NOT_FOUND`.

### 그 밖
- `common.security.Ownership.requireOperator(account)`를 더했다. 운영자 ID를 심사 결과에 남기고, 경로 규칙(`/operator/**`)이 빠졌을 때를 대비해 이중 확인한다(다른 역할 403 `FORBIDDEN`).
- 진열 상품 엔티티 `product.Product`(쓰기: `Product.listUpcoming`)를 새로 만들었다. 공개 상품 API(ROC-111)는 이 엔티티를 그대로 쓰거나 넓혀 쓴다.

## 고려한 대안
- 같은 키 재요청에 현재 심사 상태로 다시 만든 응답(예: 승인 뒤면 `status: approved`): 같은 키에 다른 본문이 나가 ADR-012의 "기존 결과"와 어긋나고, 진열 요청의 결과(심사 대기 생성)와 심사 결과가 섞인다. 처음 응답을 그대로 재생했다.
- 응답 본문 전체를 표에 저장(`responseBody jsonb`): 정확한 재생이 되지만 응답 모양이 바뀌면 옛 기록이 맞지 않고, 진열 요청 응답은 자원 ID만으로 다시 만들 수 있어 제안 컬럼대로 `resourceId`만 저장했다.
- 기록을 Redis에 두기: 작업(심사 생성)과 기록이 한 트랜잭션으로 묶이지 않아, 하나만 남는 경우가 생긴다. DB 표로 두었다.
- 기록을 작업보다 먼저 넣기(선행 insert): `resourceId`가 그때는 없어 NULL을 허용해야 한다. advisory lock으로 줄 세우면 NOT NULL을 지킬 수 있어 고르지 않았다.
- UNIQUE 위반 뒤 새 트랜잭션에서 기존 기록을 읽어 재생: 실패한 트랜잭션의 작업을 롤백하고 다시 읽는 흐름을 호출하는 쪽마다 만들어야 한다. 잠금으로 위반 자체가 생기지 않게 했다.
- 헤더를 `@RequestHeader`로 받기: 방화벽이 거부한 값이 소유 확인보다 먼저 500으로 나가 고르지 않았다. 전역 예외 처리기에서 `RequestRejectedException`을 400으로 바꾸는 방법도 있지만 다른 API의 동작까지 바뀌고, 여전히 소유 확인보다 먼저라 헤더를 서비스에서 읽게 했다.
- 같은 키 다른 요청에 새 코드(예: `IDEMPOTENCY_KEY_REUSED`)나 422: 문서에 없는 코드를 만들지 않기로 해 409 `CONFLICT`(details 없음)를 썼다(사용자 결정).
- 운영자 목록 커서를 공통 클래스로 뽑기: ROC-113 코드를 고쳐야 하고 공통 형식은 ROC-14에서 정하기로 해, 기존 커서를 그대로 재사용했다.
- 운영자 상세의 `history`에 이 등록 건의 다른 심사 전부(뒤에 제출된 것 포함): 명세가 "이전 심사 이력"이라 이 심사보다 먼저 제출된 것만 준다. 이 심사 자신은 상단에 있어 넣지 않는다.

## 영향
- 바뀌는 것: backend V2 마이그레이션(표 16개·컬럼 129개·관계 25개), `common.idempotency`(새 패키지, 헤더는 `header(request)`로 소유 확인 뒤에 읽음), `common.security.Ownership`(`requireOperator`), `ErrorCode`(3개), `product`(새 패키지: `Product`·`ProductRepository`), `productdraft`(진열 요청 API, 운영자 심사 API `OperatorProductReviewController`, `ProductReviewService`, 목록 쿼리, `ProductDraft`·`ProductReview` 상태 전이), README(주소 표·구조·Idempotency-Key 사용법).
- 가상 주문(팀원): `IdempotencyService`를 같은 방법으로 쓴다. `requestType` = `virtual_order`, `resourceId` = virtualOrder.id, 요청 해시에는 정규화한 주문 본문을 넣는다. 순서는 진열 요청과 같다: 트랜잭션 시작 → 필요한 업무 행 잠금(있다면 여기서만) → 권한(소비자) → 헤더(`requireKey(header(request))`) → `execute`(재생이면 실행하지 않음; action 안에서 업무 조건 검사·주문 INSERT, 기존 행을 새로 잠그지 않음) → 재생이어도 처음 응답과 같게 만든다.
- frontend: 진열 요청마다 새 키를 만들고(예: `submit-{uuid}`), 응답을 못 받아 다시 보낼 때만 같은 키를 쓴다. 409 `CONFLICT`는 키 재사용 오류·이미 승인/반려된 등록 건이다. `error.code`로 안내를 나눈다.
- 수정해야 할 문서
  - Confluence 데이터 스키마: `idempotencyRecord` 표 추가(머리말 "표 15개 · 관계 25개 · 컬럼 121개" → 표 16개·컬럼 129개).
  - 백엔드 API 명세서 §3(Idempotency-Key 저장 범위·길이·같은 키 다른 요청 409·재생 응답), §6(진열 요청 확인 순서, 승인·반려된 등록 건 409 `CONFLICT`, 메시지), §7(운영자 목록 페이지네이션·조회 조건 오류, 상세 응답 모양, 없는 심사 404 `NOT_FOUND`, 재승인 409 `CONFLICT`).
- 후속 작업: ROC-129(진열 요청에 문구 검사 pass 조건과 `CONTENT_CHECK_FAILED`), ROC-130(반려 API, 반려된 등록 건 재요청), ROC-132(심사 대기·진열 중 수정 차단), ROC-111(공개 상품 API — 위 규칙), ROC-121(이미지 업로드), ROC-175(상세 `mainProductImage.url`, 완료), ROC-14(공통 페이지네이션·오류 코드).

## 확인 필요
- **아직 갱신하지 않은 문서**: Confluence 데이터 스키마(`idempotencyRecord` 추가, 머리말 표 15→16개·컬럼 121→129개·관계 25개 그대로)와 백엔드 API 명세서 §3(Idempotency-Key 저장·길이 255바이트·같은 키 다른 요청 409·재생 응답)·§6(진열 요청 확인 순서·409 `CONFLICT`)·§7(목록 페이지네이션, 상세 응답 모양, 404 `NOT_FOUND`, 승인 409 `CONFLICT`). 이 Task에서는 저장소 ADR·README만 고쳤다.
- Flyway 버전 조율: 가상 주문 등 다른 브랜치가 V2를 쓰면 병합 때 충돌한다. 먼저 병합되는 쪽이 V2를 갖고, 나머지는 번호를 올린다.
- Idempotency-Key 유효 기간: 문서에 없어 기록을 만료·삭제하지 않는다. 기간(예: 24시간)을 정하면 만료 뒤 같은 키를 새 요청으로 볼지, 오래된 기록을 지울지 함께 정한다.
- 같은 키로 다른 요청을 보냈을 때의 응답 코드: 지금은 409 `CONFLICT`(details 없음). 422나 전용 코드로 바꿀지 ROC-14에서 정한다.
- 운영자 상세 응답 모양(위)은 명세에 예시가 없어 정했다. 운영자 화면 설계와 맞춰 확인한다.
- 공통 ADR로 올릴지(가상 주문 담당과 공유).
- 승인된 등록 건의 재요청(지금 409 `CONFLICT`)과 이미 진열 상품이 있는 등록 건의 재승인 정책: 진열 중 수정(BR-018)·내린 상품 재진열이 정해지면 다시 본다.
- 운영자 계정이 DB에서 사라진 토큰으로 승인하면 `operatorId` 외래 키 위반(500)이다. 운영자 삭제 정책이 없어 따로 막지 않았다.
- 오류 코드 이름과 메시지는 제안이다. ROC-14에서 확정한다.
