# 상품 등록 건 API: 저장·조회 범위, 명세 밖 입력 오류, 임시 목록 페이지네이션

- 상태: 확정(일부 대체됨 → 2026-10-29-content-check.md: 수정본 저장 productCheck / 2026-10-29-listed-product-edit-lock.md: 진열된 등록 건 저장 409 / 2026-11-03-revision-key-features.md: 필수값·companyDescription·description / 2026-11-03-product-total-amount.md: 필수값에 totalAmount(price 뒤)·형식 오류 INVALID_INPUT(totalAmount))
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-113(후속 ROC-129·ROC-132·ROC-114·ROC-121·ROC-14), Confluence 백엔드 API 명세서 §3·§6 · 데이터 스키마 productDraft·productRevision · 공통 ADR-006·ADR-009·ADR-010 · FR-014 · AIR-002 · AC-10, `2026-10-29-role-access-rules.md`

## 배경
API 명세서 §6 [초안]은 등록 건 생성(`POST /product-drafts`), 목록(`GET /product-drafts`), 상세(`GET /product-drafts/{productDraftId}`), 수정본 저장(`POST /product-drafts/{productDraftId}/revisions`)의 요청·응답과 오류 코드를 정했다.
ADR-006은 수정본을 "저장할 때마다 새 행을 추가하는 불변 기록"으로 정했다.
명세는 목록의 JSON 모양·기본 크기·정렬, 없는 카테고리·이미지에 대한 오류, 여러 오류가 겹칠 때의 순서, 키워드 정리 규칙, 동시 저장을 정하지 않았다.
ROC-113(직접 입력 초안 저장·조회)을 구현하려면 이 부분을 정해야 했다.

## 결정
- 이번 범위는 저장·조회만이다.
  - 문구 검사(`productCheck` 생성, AIR-004)는 ROC-129. 수정본 저장 응답의 `productCheck`는 그때까지 항상 `null`이다.
  - 상세의 `latestProductCheck`는 최신 수정본의 가장 최근 `productCheck` 행(checkedAt 내림차순)이고, 없으면 `null`이다.
  - 심사 대기 중 저장 409 `REVIEW_PENDING`, 진열 중 수정 409 `PRODUCT_LISTED`(BR-018)는 ROC-132. 지금은 등록 건 상태와 관계없이 수정본을 저장한다.
  - 진열 요청·심사는 ROC-114, 이미지 업로드는 ROC-121.
- 소유 확인(`2026-10-29-role-access-rules.md`): 경로 규칙 `/product-drafts/**`가 기업만 통과시킨다. 단건은 등록 건을 읽은 직후, 입력 검증·쓰기·응답 만들기보다 먼저 `Ownership.requireOwnedBy`로 확인한다. 없으면 404 `DRAFT_NOT_FOUND`, 다른 기업 것이면 403 `FORBIDDEN_COMPANY`(응답에 그 등록 건 데이터 없음). 목록은 토큰의 기업 ID를 조회 조건으로만 쓴다.
- 오류 코드 추가(`ErrorCode`, 공통 코드 뒤): `INVALID_ENTRY_PATH`(400), `DRAFT_NOT_FOUND`(404), `REQUIRED_FIELD_MISSING`(400), `INVALID_TEST_PRICE`(400), `TOO_MANY_KEYWORDS`(400). 이름은 명세 그대로, 메시지는 명세에 없어 정했다.
- 등록 건 생성: `entryPath`가 없거나(본문 없음 포함) `analysis`·`direct`가 아니면 400 `INVALID_ENTRY_PATH`. 대소문자를 바꾼 값도 거부한다.
- 수정본 저장 검증 순서(앞에서 걸린 하나만 응답)
  1. 등록 건 없음 404 `DRAFT_NOT_FOUND` → 다른 기업 403 `FORBIDDEN_COMPANY`
  2. 필수값 누락 400 `REQUIRED_FIELD_MISSING`: `name`·`categoryId`·`price`·`unitLabel`·`keyFeatures`·`description`·`mainProductImageId` 중 빠진 것을 **모두** `details.fields`(`field`, `reason`)로 준다. 문자열 필드는 키 없음·null·공백 문자열, `categoryId`·`price`는 키 없음·null이 누락이다. 본문이 없으면 일곱 항목 모두. (처음에는 `companyDescription`이 필수였고 `keyFeatures`·`description`이 없었다. ROC-172에서 바꿈 → `2026-11-03-revision-key-features.md`. ROC-180에서 `price` 뒤에 `totalAmount`를 더해 여덟 항목 → `2026-11-03-product-total-amount.md`)
  3. `price`·`categoryId`가 int 범위의 정수가 아니면 400 `INVALID_INPUT`(둘 다면 두 항목 모두 `details.fields`). 소수(`100.9`, `100.0`), 지수 표기(`1e2`), 문자열(`"100"`, `""`), 불리언·배열·객체, int 범위를 넘는 정수가 여기에 걸린다. 잘라서(100.9 → 100) 저장하지 않는다. (ROC-180: 같은 단계에서 `totalAmount`도 본다. 0보다 크고 99999999.99 이하, 끝의 0을 뺀 소수 둘째 자리까지인 JSON 숫자만 통과하고 지수 표기는 허용 → `2026-11-03-product-total-amount.md`)
     - 두 필드는 JSON 값 그대로(`JsonNode`) 받아 서비스에서 검사한다. 숫자 필드로 받으면 Spring Boot 기본 매퍼가 소수를 잘라 정수로 바꾸고(`ACCEPT_FLOAT_AS_INT`), 문자열은 본문 해석 단계에서 소유 확인보다 먼저 `details` 없는 400이 된다. 전역 Jackson 설정은 바꾸지 않았다.
  4. 테스트 가격 100원 미만 400 `INVALID_TEST_PRICE`
  5. 키워드 11개 이상 400 `TOO_MANY_KEYWORDS`
  6. 카테고리·대표 이미지 400 `INVALID_INPUT`. 둘 다 틀리면 두 항목을 함께 `details.fields`에 담는다.
- 예외: 본문 자체를 해석할 수 없는 요청(깨진 JSON, 위 두 필드 밖의 필드에 Jackson이 변환하지 못하는 타입. 예: `keywords`에 객체. ROC-180 뒤에는 BigDecimal 범위를 넘는 지수나 1000자가 넘는 `totalAmount` 숫자도)은 지금처럼 컨트롤러에 닿기 전 400 `INVALID_INPUT`(`details` 없음)으로 응답한다. 등록 건을 읽기 전이라 소유 확인보다 먼저지만, 등록 건 데이터를 읽지도 응답하지도 않아 다른 기업 데이터가 새지 않는다. 대신 프론트는 어느 입력란이 틀렸는지 표시할 수 없다.
- 명세 오류 표에 없는 입력 오류는 새 코드 없이 400 `INVALID_INPUT` + `details.fields`로 응답한다.
  - `categoryId`: 없는 카테고리 "없는 카테고리입니다.", 세부 카테고리(depth 3)가 아니면 "세부 카테고리를 선택해 주세요."
  - `mainProductImageId`: 형식이 틀린 ID, 없는 이미지, 다른 기업 이미지, 운영 제작 이미지(`companyId` NULL)를 모두 같은 "없는 이미지입니다."로 응답한다. 다른 기업 이미지가 있는지 응답으로 드러내지 않는다. 형식 오류도 같은 안내를 하려고 이 필드만 문자열로 받는다.
- 저장 값 정리
  - `keywords`: 원소의 앞뒤 공백을 빼고 빈 원소(null·공백)를 버린다. 순서와 중복은 그대로 둔다. 개수 제한(10개)은 정리한 뒤의 개수로 본다. 보내지 않으면 빈 목록.
  - `name`·`unitLabel`·`keyFeatures`·`description`은 앞뒤 공백을 빼고 저장한다.
  - ROC-172 전에는 `companyDescription`(받은 그대로 저장)이 있었고, `description`(소개문)은 선택이라 비우면 `null`로 저장해 승인 때 `companyDescription`을 썼다. 지금은 `companyDescription`이 없고 `description`이 필수다(`2026-11-03-revision-key-features.md`).
  - 문자열 길이 상한은 두지 않는다.
- 수정본 번호와 시각
  - 등록 건 행을 `PESSIMISTIC_WRITE`(SELECT … FOR UPDATE)로 잠근 뒤 `max(revisionNo) + 1`을 매긴다. 같은 등록 건에 동시에 저장해도 번호가 겹치지 않고 차례로 쌓인다. `unique(productDraftId, revisionNo)`가 마지막 방어선이다.
  - 저장하면 등록 건의 `latestProductRevisionId`를 새 수정본으로, `updatedAt`을 새 수정본의 `createdAt`으로 바꾼다. 스키마 설명은 `updatedAt`을 "상태 변경 시각"이라 했지만, 목록 정렬 기준으로 쓰려고 수정본 저장도 반영한다.
  - 시각은 DB의 `clock_timestamp()`로 매긴다. `now()`는 트랜잭션 시작 시각이라, 잠금을 기다린 저장이 앞선 저장보다 이른 시각을 받을 수 있어 쓰지 않는다. 등록 건 생성 시각도 같은 시계로 매긴다.
  - 수정본 엔티티는 `@Immutable`이라 저장한 행을 UPDATE하지 않는다.
- 목록 페이지네이션은 **이 목록에만 임시로** 적용한다. 공통 규칙은 ROC-14에서 정하고, 정해지면 이 목록도 맞춘다.
  - 응답 `{ "items": [...], "nextCursor": ... }`. 마지막 페이지면 `nextCursor`는 `null`.
  - 항목 `{ id, entryPath, status, name, price, productId, updatedAt }`. `name`·`price`는 최신 수정본 값이고, 수정본이 없으면 `null`.
  - 정렬: `updatedAt` 내림차순, 같으면 `id` 내림차순.
  - `cursor`: 마지막 항목의 `{"updatedAt":"<ISO 8601 UTC>","id":"<uuid>"}`를 base64url(패딩 없음)로 감싼 불투명 문자열. 그 위치보다 뒤(keyset)부터 읽는다. 커서에는 기업 정보가 없고 조회 조건은 언제나 토큰의 기업 ID라, 다른 기업의 커서를 넣어도 자사 등록 건만 나온다.
  - `size`: 기본 20, 1~100 정수.
  - `status`: `draft`·`pending`·`approved`·`rejected` 중 하나. 생략하면 전체.
  - 빈 문자열(`?status=`, `?cursor=`, `?size=`)은 생략과 같게 본다.
  - 해석할 수 없는 `cursor`, 범위 밖·정수가 아닌 `size`, 허용되지 않은 `status`는 400 `INVALID_INPUT`. 틀린 항목을 모두 `details.fields`에 담는다.
  - 커서의 시각이 연도 1~9999 밖이거나 마이크로초보다 정밀하면(서버가 만들 수 없는 값) 해석할 수 없는 커서와 같이 400 `INVALID_INPUT`(`cursor`)이다. 조작한 커서가 PostgreSQL 범위 오류(500)로 가지 않게 한다.
- 상세: 수정본이 없으면 `latestRevision: null`. `reviews`는 이 등록 건의 `productReview`를 `submittedAt` 내림차순(같으면 id 내림차순)으로, 없으면 `[]`. 반려 사유(`reason`)는 그대로 준다(08). 응답 모양은 명세 예시와 같은 8개 필드다.
- 시각은 모두 ISO 8601 UTC(`...Z`)로 응답한다.
- 엔티티: 연관(`@ManyToOne`) 대신 외래 키 값(`companyId`, `productDraftId`, `categoryId`, `mainProductImageId` 등)을 필드로 둔다. 소유 확인에 `companyId` 값만 필요하고, 지연 로딩 없이 읽기 위해서다. `text[]`는 `@JdbcTypeCode(SqlTypes.ARRAY) List<String>`, `jsonb`는 `@JdbcTypeCode(SqlTypes.JSON)`으로 매핑해 `ddl-auto=validate`를 통과한다. `Category`·`ProductImage`·`ProductCheck`는 이번에는 읽기 전용(`@Immutable`)이다.

## 고려한 대안
- 명세 밖 입력 오류마다 새 코드(`CATEGORY_NOT_FOUND`, `IMAGE_NOT_FOUND` 등): 문서에 없는 코드를 만들지 않기로 해 `INVALID_INPUT` + `details.fields`를 썼다(사용자 결정).
- 다른 기업 이미지를 403 `FORBIDDEN_COMPANY`로 거부: 이미지 ID만으로 다른 기업 이미지가 있는지 알 수 있게 된다. 요청 대상은 자사 등록 건이고 이미지는 입력 값이라 "없는 이미지"와 같은 400으로 숨겼다.
- 필수값 누락을 첫 항목 하나만 응답: 명세가 "빠진 항목을 `details.fields`로 안내"라 화면이 한 번에 모두 표시하도록 전부 담았다.
- 수정본 번호를 잠금 없이 `max + 1`로 매기고 UNIQUE 위반 시 재시도: 재시도 횟수·실패 처리를 따로 정해야 한다. 등록 건 하나의 저장은 드물고 짧아 행 잠금으로 줄 세웠다.
- 오프셋 페이지네이션(`page`): API 명세 §3이 커서 방식이라 쓰지 않았다.
- 커서를 서명·암호화: 커서에 들어 있는 값(시각·등록 건 ID)은 그 기업이 이미 받은 값이고, 조회 조건이 토큰의 기업 ID라 위조해도 다른 기업 데이터는 나오지 않는다. 공통 규칙(ROC-14)에서 다시 본다.

## 영향
- 바뀌는 것: backend `productdraft`(새 패키지: API·서비스·엔티티·목록 쿼리·커서), `category`·`productimage`(읽기 전용 엔티티), `ErrorCode`(5개 추가), README(주소 표·구조).
- 마이그레이션은 바꾸지 않았다.
- frontend: 목록은 `nextCursor`를 그대로 다음 요청의 `cursor`로 보낸다. `error.code`로 안내를 나누고, `REQUIRED_FIELD_MISSING`·`INVALID_INPUT`은 `details.fields[].field`로 해당 입력란을 표시한다. 수정본 저장 응답의 `productCheck`는 ROC-129 전까지 `null`이다.
- 수정해야 할 문서: 백엔드 API 명세서 §6(목록 응답 JSON·커서·기본 크기·정렬, 명세 밖 입력 오류의 `INVALID_INPUT`, 검증 순서, 키워드 정리, 오류 메시지)
- 후속 작업: ROC-129(문구 검사, 저장 응답의 `productCheck`), ROC-132(`REVIEW_PENDING`·`PRODUCT_LISTED` 차단), ROC-114(진열 요청·심사), ROC-121(이미지 업로드, `ProductImage` 쓰기), ROC-14(공통 페이지네이션·오류 코드 확정)

## 확인 필요
- 공통 페이지네이션 규칙(기본 크기·최대 크기·정렬·커서 형식)은 ROC-14에서 정한다. 정해지면 이 목록의 임시 규칙을 맞춘다.
- 운영 제작 이미지(`imageType` internal, `companyId` NULL)를 기업 수정본의 대표 이미지로 쓸 수 있는지. 지금은 쓸 수 없게(없는 이미지로) 처리했다.
- 심사 대기(pending) 중 수정본 저장 정책(`REVIEW_PENDING`)은 API 명세에서 "확인 필요"다. ROC-132에서 정한다. 그 전까지는 pending·approved 등록 건에도 저장된다(스키마 설명의 "승인된 등록 건에는 수정본을 더 저장하지 않는다"도 ROC-132에서 막는다).
- 닫힌 카테고리(`isOpen` false)의 세부 카테고리를 수정본에 쓸 수 있는지. 지금은 막지 않는다.
- 목록이 `updatedAt` 정렬이라, 페이지를 넘기는 동안 어떤 등록 건에 수정본이 저장되면 그 건이 맨 위로 올라가 이번 탐색에서 빠질 수 있다(이미 본 건이 다시 나오지는 않는다). 탐색 중 변경을 어떻게 다룰지(생성 시각 정렬, 스냅숏 등) ROC-14에서 다시 검토한다.
- 키워드 중복 제거·길이 상한, 문자열 필드 길이 상한은 문서에 없다.
- 오류 코드 이름과 메시지는 제안이다. ROC-14에서 확정한다.
