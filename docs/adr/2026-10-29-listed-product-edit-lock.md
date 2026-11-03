# 진열 중 수정·재심사 차단: 수정본 저장·진열 재요청 409 PRODUCT_LISTED

- 상태: 확정(일부 대체됨 → 2026-11-02-product-review-reject-resubmit.md: 반려된 등록 건 재요청)
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-132(에픽 07-05, 후속 ROC-130·ROC-131), Confluence 백엔드 API 명세서 §6(수정본 저장 오류 표·진열 요청)·§14 · 데이터 스키마 product·productRevision · 공통 ADR-006(D-14) · BR-018, `2026-10-29-product-draft-api.md`, `2026-10-29-product-review-submit-approve.md`, `2026-10-29-content-check.md`

## 배경
BR-018은 "진열된 테스트 상품의 내용은 수정하지 않는다. 진열 중 수정과 재심사는 MVP에서 제외한다"이고, ADR-006도 진열 중인 상품은 수정하지 않는다고 정했다. 데이터 스키마는 "승인된 등록 건에는 수정본을 더 저장하지 않는다(진열 중 수정 없음)", "기업은 자기 상품을 언제든 내릴 수 있다(status = hidden)"라고 했다.
API 명세서 §6 수정본 저장 오류 표에는 409 `PRODUCT_LISTED`("이미 승인돼 진열된 등록 건은 수정본을 저장할 수 없음")와 409 `REVIEW_PENDING`("심사 대기 중에는 수정본을 바꿀 수 없음(확인 필요)")이 있고, §14는 "심사 대기 중 수정본 저장을 막을지, 내린 상품을 다시 진열할 수 있는지"를 결정 필요로 남겼다.
ROC-113·ROC-114는 이 차단을 ROC-132로 미뤄, 지금까지는 승인된 등록 건에도 수정본이 저장되고 승인된 등록 건의 진열 재요청은 409 `CONFLICT`였다. 완료 기준 "진열 중 수정과 재심사가 수행되지 않는다"를 맞추려면 막는 범위·확인 순서·코드를 정해야 했다.

## 결정

### 진열된 등록 건의 판단
- 등록 건 `status`가 `approved`이거나 `productId`가 있으면 진열된 등록 건이다(`ProductDraft.isListed`). `approved`는 DB CHECK로 `productId`가 있어야 하므로, `productId`가 있는데 `draft`·`pending`·`rejected`인 어긋난 데이터(직접 수정 등)도 진열된 것으로 본다(수정본 저장·진열 요청 모두 409).
- **상품을 내려도(`product.status = hidden`) 등록 건은 `approved`로 남으므로 계속 막는다.** 내린 상품의 재진열·재심사는 하지 않는다(확인 필요).
  - ROC-131에서 상품 내리기를 구현: `docs/adr/2026-11-02-product-hide.md`(내린 뒤에도 이 차단은 그대로)

### 수정본 저장 `POST /api/v1/product-drafts/{productDraftId}/revisions`
- 진열된 등록 건이면 409 `PRODUCT_LISTED`. 수정본·문구 검사 행을 만들지 않고 등록 건(`latestProductRevisionId`·`updatedAt`)과 진열 상품도 바꾸지 않는다.
- 확인 순서: 404 `DRAFT_NOT_FOUND` → 403 `FORBIDDEN_COMPANY` → **409 `PRODUCT_LISTED`** → 기존 입력 검증(`REQUIRED_FIELD_MISSING` → 가격·카테고리 형식 `INVALID_INPUT` → `INVALID_TEST_PRICE` → `TOO_MANY_KEYWORDS` → 카테고리·이미지 `INVALID_INPUT`). 필수값이 빠진 본문·본문 없음도 진열된 등록 건이면 409다. 다른 기업은 진열 여부와 관계없이 403이 먼저라, 남의 등록 건이 진열됐는지 드러나지 않는다.
  - 예외: 본문 자체를 해석할 수 없는 요청(깨진 JSON 등)은 지금처럼 컨트롤러에 닿기 전 400 `INVALID_INPUT`이다(`2026-10-29-product-draft-api.md`).
- **등록 건 행 잠금(`SELECT … FOR UPDATE`, 기존 `findByIdForUpdate`) 아래에서 판단한다.** 승인과 동시에 들어온 저장은 둘 중 하나다.
  - 저장이 먼저 등록 건 행을 잡으면: 저장이 커밋된 뒤 승인이 진행되고, 승인은 언제나 심사 대상 수정본(`productReview.productRevisionId`)으로 진열한다(ROC-114). 새 수정본은 승인 전 시각이고 진열 상품 내용에는 들어가지 않는다.
  - 승인이 먼저 잡으면: 저장은 승인 커밋을 기다렸다가 `approved` 행을 읽고 409다. 승인 뒤 새 수정본이 생기지 않는다.
- 교착 판단: 승인은 심사 행 → 등록 건 행 순으로 잠그고, 저장은 등록 건 행만 잠그며 심사 행을 잠그지 않는다. 저장이 기다리는 자원(등록 건 행)을 쥔 쪽은 다른 자원을 기다리지 않으므로 순환이 없다. 저장의 INSERT가 잡는 외래 키 공유 잠금(`productDraft`는 이미 잠근 자기 행, `category`·`productImage`는 공유 잠금끼리)도 승인이 쥔 배타 잠금과 겹치지 않는다. 두 순서를 강제한 테스트와 동시 실행 테스트로 확인했다(`ListedProductEditLockApiTests`).

### 진열 요청 `POST /api/v1/product-drafts/{productDraftId}/submit` (재심사 차단)
- 승인된(진열된) 등록 건의 진열 요청을 409 `CONFLICT`에서 **409 `PRODUCT_LISTED`**로 바꾼다. 수정본 저장과 같은 코드라 프론트가 같은 안내를 쓴다. 심사는 생기지 않는다.
- 반려된 등록 건은 ROC-130 범위라 기존 409 `CONFLICT`를 유지한다. 심사 대기는 기존 409 `REVIEW_ALREADY_PENDING`.
  - ROC-130에서 구현: `docs/adr/2026-11-02-product-review-reject-resubmit.md`
- 확인 순서는 바뀌지 않는다: 404 → 403 → 헤더 400 → **같은 키 재생** → 상태 409(진열됨 `PRODUCT_LISTED` → 대기 `REVIEW_ALREADY_PENDING` → 반려 `CONFLICT`) → `NO_REVISION` → `REQUIRED_FIELD_MISSING` → `CONTENT_CHECK_FAILED`. 상태 검사는 `IdempotencyService.execute`의 작업 안이라 재생이 먼저다. **승인 전에 보낸 같은 키의 재요청은 승인 뒤에도 처음 응답(201, `status: pending`)을 재생한다**(ROC-114 규칙 그대로). 새 키로 보낸 요청만 409다.
- 승인 API의 "이미 진열 상품(`productId`)이 있으면 409 `CONFLICT`"(방어 검사)는 그대로 둔다.
- 진열 요청 첫 단계(검사 행이 없는 최신 수정본을 먼저 검사해 커밋, `2026-10-29-content-check.md`)는 진열된 등록 건이면 검사하지 않고 넘어간다. 이어지는 단계가 409로 막으므로, 막힐 요청이 검사 행을 남기지 않게 한다.

### 진열 상품(product) 자체
- 진열 상품 내용을 고치는 API는 명세에 없고 만들지 않는다. `PATCH /company/products/{id}`는 `status = hidden`만 다루며 ROC-131 범위다.
- `product.Product` 엔티티에 내용 필드(이름·가격·용량·소개문·키워드·이미지·카테고리) setter가 없음을 확인했다. 생성은 승인 때 `Product.listUpcoming`뿐이다. README 「진열 상품 공개 규칙」에 원칙을 적었다.

### 심사 대기(pending) 중 저장
- **`REVIEW_PENDING`은 넣지 않는다.** 명세가 "확인 필요"라서다. 지금처럼 저장은 201이고, 승인은 심사 대상 수정본으로 진열한다(ROC-114). 대기 중 저장한 수정본은 진열 상품에 반영되지 않는다.

### 오류 코드 추가(`ErrorCode`, 공통 코드 뒤, 상품 등록 건·수정본 묶음)
- `PRODUCT_LISTED`(409) "승인된 상품은 내용을 바꾸거나 다시 진열 요청할 수 없습니다." 이름은 명세 그대로, 메시지는 명세에 없어 정했다. 공통 `CONFLICT`보다 뒤라 `fromStatus(409)`는 그대로 `CONFLICT`다.

## 고려한 대안
- `REVIEW_PENDING` 도입(심사 대기 중 저장도 409): 명세가 "확인 필요"이고, 막으면 기업이 심사 중 발견한 오류를 초안으로라도 남길 수 없다. 승인은 이미 심사 대상 수정본으로 진열하므로 대기 중 저장이 진열 내용을 바꾸지 않는다. 팀 결정 전까지 넣지 않았다.
- 승인된 등록 건의 진열 재요청을 409 `CONFLICT`로 유지: 같은 "진열 중이라 바꿀 수 없음" 상황에 수정본 저장은 `PRODUCT_LISTED`, 진열 요청은 `CONFLICT`라 프론트가 안내를 나눠야 하고, `CONFLICT`는 같은 키 다른 요청·반려 재요청과도 섞인다. 명세의 `PRODUCT_LISTED`(BR-018 근거)를 함께 썼다.
- 상품 상태(`product.status = listed`)로만 판단(내리면 다시 저장 허용): 내린 상품의 재진열·재심사 흐름이 정해지지 않았고, 저장만 열면 반영할 길이 없는 수정본이 쌓인다. 등록 건 상태로 판단해 계속 막았다.
- 입력 검증 뒤에 `PRODUCT_LISTED` 확인: 진열된 등록 건에 잘못된 본문을 보내면 400 안내를 받고 고쳐 보내도 결국 409라, 상태 충돌을 먼저 알린다.
- 잠금 없이 상태만 읽고 판단: 승인과 동시에 들어온 저장이 승인 커밋 직전의 `pending`을 읽고 승인 뒤에 새 수정본을 남길 수 있다. 수정본 번호 때문에 이미 잡던 등록 건 행 잠금 아래에서 판단했다.

## 영향
- 바뀌는 것: backend `ErrorCode`(`PRODUCT_LISTED` 1개), `productdraft.ProductDraft`(`isListed`), `ProductDraftService.saveRevision`(409 확인), `ProductReviewService`(승인된 등록 건 409 코드 변경, 진열 요청 첫 단계가 진열된 등록 건이면 검사하지 않음), 테스트(`ListedProductEditLockApiTests` 추가, `ProductReviewApiTests`의 승인된 등록 건 재요청 기대값 `CONFLICT` → `PRODUCT_LISTED`), README(주소 표·「진열 상품 공개 규칙」).
- 마이그레이션은 바꾸지 않았다.
- frontend: 수정본 저장·진열 요청 모두 `error.code === "PRODUCT_LISTED"`면 "승인된 상품은 내용을 바꾸거나 다시 진열 요청할 수 없음" 안내(편집 화면 잠금)를 쓴다. 진열 요청의 409 `CONFLICT`는 이제 같은 키 다른 요청·반려된 등록 건(ROC-130 전)만이다.
- 수정해야 할 문서: 백엔드 API 명세서 §6 — 수정본 저장 오류 표의 `PRODUCT_LISTED` 범위(승인된 등록 건, 상품을 내린 경우 포함)와 확인 순서(404 → 403 → 409 → 입력 검증), 진열 요청(submit) 오류 표에 `PRODUCT_LISTED`(승인된 등록 건) 추가와 재생 우선. `2026-10-29-confluence-spec-gaps.md` 표에 한 줄 추가했다. 이 Task에서는 Confluence 원문을 고치지 않았다.
- 이전 ADR과의 관계: `2026-10-29-product-review-submit-approve.md`의 "승인된 등록 건 재요청 409 `CONFLICT`"와 `2026-10-29-product-draft-api.md`의 "ROC-132 전까지 상태와 관계없이 저장"은 이 ADR로 바뀌었다(기존 파일은 그대로 둠).
- 후속 작업: ROC-130(반려된 등록 건 재요청), ROC-131(상품 내리기 — 내려도 이 차단은 그대로).

## 확인 필요
- `REVIEW_PENDING`: 심사 대기 중 수정본 저장을 막을지(API 명세 §6·§14). 지금은 허용하고 승인은 심사 대상 수정본으로 진열한다.
- 내린 상품(hidden)을 다시 진열할 수 있는지(§14). 지금은 등록 건이 approved로 남아 수정본 저장·진열 요청 모두 409다. 재진열을 열면 이 판단(`isListed`)과 승인 API의 "이미 진열 상품이 있으면 409 `CONFLICT`"를 함께 다시 본다.
- 진열 중 수정·재심사가 MVP 이후 들어올 때: 새 수정본을 심사해 기존 `product`를 고칠지 새 상품을 만들지, 반응 수집 기간(`listedAt`)과 지표를 어떻게 이을지, `publishedProductRevisionId` 갱신 규칙을 정해야 한다. 그때 `Product`에 내용 변경 메서드를 더한다.
- 오류 코드 이름과 메시지는 제안이다. ROC-14에서 확정한다.
