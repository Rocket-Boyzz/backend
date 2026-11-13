# 상품 내리기: PATCH /company/products/{productId}, 내린 상품의 공개 조회·행동 이벤트·주문 차단

- 상태: 확정(일부 대체됨 → [2026-11-02-product-hidden-at.md](2026-11-02-product-hidden-at.md): 내릴 때 `hiddenAt`도 기록, V6 마이그레이션·CHECK 추가 / 일부 대체됨 → [2026-11-03-event-duplicate-before-product-check.md](2026-11-03-event-duplicate-before-product-check.md): 이미 저장된 id는 상품 확인보다 중복 판정이 먼저라 내린 뒤 재전송도 202 `duplicates`(공통 ADR-026 결정 1))
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-131, Confluence 백엔드 API 명세서 §7(상품 내리기)·§9(행동 이벤트)·§14 · 데이터 스키마 product · 공통 ADR-006 · 공통 ADR-026(행동 이벤트 중복) · FR-048, `2026-10-29-shopping-product-api.md`, `2026-10-29-listed-product-edit-lock.md`, `2026-10-29-role-access-rules.md`

## 배경
FR-048은 "내린 상품은 장보기·검색·상세에서 빠지고 이후 행동 이벤트가 수집되지 않는다. 이미 수집된 데이터는 대시보드에서 계속 조회된다"이고, ADR-006은 행을 지우지 않고 상태로 표현한다고 정했다.
API 명세서 §7 [초안]은 `PATCH /company/products/{productId}`, 요청 `{ "status": "hidden" }`, 응답 200 `{ id, name, price, status, listedAt, productDraftId }`, 오류 400 `INVALID_STATUS`(hidden 외의 값)·403 `FORBIDDEN_COMPANY`(다른 기업의 상품 또는 기업과 연결되지 않은 기존 상품)만 정했다. 없는 상품, 확인 순서, 이미 내린 상품, 본문 없음은 정하지 않았다.
장보기 목록·상세(`ShoppingProductQuery`)와 가상 주문(`VirtualOrderStore`)은 이미 `status = 'listed'`만 받지만, 행동 이벤트 수집(`BehaviorEventService`)은 상품 상태를 보지 않아 내린 상품의 이벤트가 저장됐다(코드 주석에 "진열 상태별 수집 규칙은 에픽 07-04"로 남겨 둠).

## 결정

### 내리기 `PATCH /api/v1/company/products/{productId}`
- 본문 `{ "status": "hidden" }`. 바꿀 수 있는 값은 `hidden` 하나다.
- 확인 순서
  1. 기업이 아님: 403 `FORBIDDEN`(경로 규칙 `/company/**`, 토큰 없음은 401 `UNAUTHORIZED`)
  2. 상품 없음: 404 `PRODUCT_NOT_FOUND`(장보기 상세와 같은 코드를 다시 씀)
  3. 기업과 연결되지 않은 기존 상품(`companyId` NULL) 또는 다른 기업 상품: 403 `FORBIDDEN_COMPANY`(`Ownership.requireOwnedBy`). 응답에 그 상품 값을 싣지 않는다.
  4. `status`가 정확히 `"hidden"`이 아님: 400 `INVALID_STATUS`. 본문 없음, 객체가 아닌 본문(`[]`, `"hidden"`, `null`), `status` 없음·`null`·문자열이 아님·`"listed"`·`"HIDDEN"`·빈 문자열을 모두 포함한다(대소문자·공백을 고치지 않는다).
  - 소유 확인이 입력 검증보다 먼저라, 남의 상품에는 본문과 관계없이 403이다. 본문 자체를 해석할 수 없으면(깨진 JSON) 컨트롤러에 닿기 전 공통 400 `INVALID_INPUT`이고, 형식이 틀린 `productId`도 다른 API처럼 400 `INVALID_INPUT`이다.
  - 예외: 본문이 있는데 `Content-Type`이 없거나 JSON이 아니면(`text/plain` 등) Spring이 컨트롤러 전에 415 `UNSUPPORTED_MEDIA_TYPE`으로 응답한다. 없는 상품·다른 기업 상품이어도 404·403보다 415가 먼저다(`2026-10-28-unlisted-http-status.md`). 빈 본문은 `Content-Type`이 없거나 `application/json`이면 컨트롤러까지 와서 400 `INVALID_STATUS`다.
  - 본문은 `JsonNode` 그대로 받는다. DTO(`String status`)로 받으면 `{"status":{}}` 같은 본문이 Jackson에서 먼저 실패해 404·403보다 400 `INVALID_INPUT`이 앞선다.
- 처리: 상품 행을 행 잠금(PESSIMISTIC_WRITE, PostgreSQL에서는 `FOR NO KEY UPDATE`)으로 읽은 뒤 `Product.hide`로 `status = hidden`, `updatedAt` = DB 시계(`clock_timestamp()`)로 바꾼다. 행을 지우지 않고, `listedAt`(반응 수집 시작일)·내용·등록 건(`approved`)은 그대로 둔다. 마이그레이션은 바꾸지 않는다(V1의 `status in ('listed','hidden')` 그대로).
- 이미 내린 상품: 아무것도 바꾸지 않고(`updatedAt` 포함) 200으로 같은 응답을 준다(멱등). `Idempotency-Key`는 받지 않는다.
- 응답 200 `{ id, name, price, status: "hidden", listedAt, productDraftId }`. `productDraftId`는 `productDraft.productId`(유일)를 거꾸로 따라가 찾고, 등록 건과 이어지지 않은 상품이면 `null`이다(지금은 소유 확인에서 기존 상품이 403이라 정상 데이터로는 생기지 않음).
- 새 오류 코드 `INVALID_STATUS`(400) "상품은 내리기(hidden)만 할 수 있습니다." 이름은 명세 그대로, 메시지는 명세에 없어 정했다.

### 재진열 없음
- hidden → listed로 바꾸는 경로는 없다. `{ "status": "listed" }`는 400 `INVALID_STATUS`다.
- 등록 건은 `approved`로 남으므로 수정본 저장·진열 요청도 계속 409 `PRODUCT_LISTED`다(`2026-10-29-listed-product-edit-lock.md` 그대로).

### 내린 상품의 공개 조회
- 장보기 목록·검색·상세는 바꾸지 않았다. 이미 `status = 'listed'`만 조회하므로 목록·검색에서 빠지고 상세는 404 `PRODUCT_NOT_FOUND`다(`2026-10-29-shopping-product-api.md`).

### 내린 상품의 행동 이벤트 `POST /api/v1/events`
- 상품 확인 SQL에 `status = 'listed'`를 더했다. 내린 상품을 가리키는 이벤트는 **없는 상품과 같은 방식**으로 400 `INVALID_EVENT` + `details.eventIds`(요청 순서)로 거부하고, 묶음 전체를 저장하지 않는다(기존 동작). 없는 상품과 내린 상품을 구분하지 않는다.
- 프론트는 이 응답을 받으면 `details.eventIds`의 이벤트만 버리고 나머지를 다시 보낸다.
- (2026-11-03 대체됨 → [2026-11-03-event-duplicate-before-product-check.md](2026-11-03-event-duplicate-before-product-check.md): 이미 저장된 id는 상품 확인보다 중복 판정이 먼저(공통 ADR-026 결정 1)라 202 `duplicates`다. 아래 문장은 당시 기록) 예외: **이미 저장된 이벤트라도 상품을 내린 뒤 같은 id로 다시 보내면 202 `duplicates`가 아니라 400 `INVALID_EVENT`다.** 상품 확인이 id 중복 판정보다 먼저이기 때문이다. 저장된 행은 그대로 남는다. 코드는 바꾸지 않았고, 프론트는 위와 같이 그 id를 버리면 된다(이미 저장돼 있으므로 잃는 데이터가 없다).
- 이벤트 수집은 상품 행을 잠그지 않는다. 내리기는 상품 행에 행 잠금(PESSIMISTIC_WRITE, PostgreSQL에서는 `FOR NO KEY UPDATE`)을 걸지만, 이벤트의 상품 읽기는 잠금 없는 일반 `SELECT`라 그 잠금을 기다리지 않는다. 그래서 내리기와 같은 순간에 처리된 묶음은 내리기 커밋 전 상태(listed)를 읽고 받아질 수 있다. 가상 주문의 상품 확인(`VirtualOrderStore`)도 같다.

### 내린 상품의 가상 주문
- 바꾸지 않았다. 기존대로 400 `PRODUCT_NOT_LISTED`(테스트로 확인).

### 이미 쌓인 데이터
- 내리기 전에 저장된 행동 이벤트·가상 주문·주문 항목·구매 이벤트는 지우거나 고치지 않는다. 대시보드 집계에 계속 쓰인다(FR-048). 테스트로 내리기 전후 행이 같음을 확인했다.

### 범위 밖
- 자사 상품 목록 `GET /company/products`는 만들지 않았다. 후속 작업이다.

## 고려한 대안
- 입력 검증(400)을 소유 확인보다 먼저: 남의 상품에 잘못된 본문을 보내면 400을 받고 고쳐 보내도 403이다. 등록 건 API와 같이 404 → 403 → 400 순서로 맞췄다.
- 이미 내린 상품에 409 `CONFLICT`: 화면이 같은 요청을 두 번 보내도(재시도·중복 클릭) 결과가 같아야 해서 200 멱등으로 했다.
- `listed`로 다시 진열 허용: 재진열·재심사 흐름이 정해지지 않았고(§14 확인 필요), 등록 건 잠금(`PRODUCT_LISTED`)과도 어긋난다.
- 내린 상품 이벤트를 조용히 버리고 202(`saved`에서 뺌): 프론트가 어떤 이벤트가 빠졌는지 알 수 없고, 없는 상품을 400으로 거부하는 기존 규칙과 달라진다.
- 내린 상품 이벤트만 따로 거부 코드(예: `PRODUCT_NOT_LISTED`): 없는 상품과 내린 상품을 구분하면 다른 기업 상품의 진열 여부가 드러나고, 프론트 처리도 같으므로 `INVALID_EVENT` 하나로 묶었다.
- 이벤트 수집 때 상품 행을 `FOR SHARE`로 잠가 내리기와 줄 세우기: 묶음마다 인기 상품 행에 잠금을 걸어 수집 처리량을 떨어뜨린다. 가상 주문과 같이 잠그지 않았다.
- 마이그레이션으로 `hiddenAt` 컬럼 추가: 지금 요구에는 `status`·`updatedAt`으로 충분해 스키마를 바꾸지 않았다.

## 영향
- 바뀌는 것: backend `product`(`Product.hide`·`STATUS_HIDDEN`, `ProductRepository.findByIdForUpdate`, 새 `CompanyProductController`·`CompanyProductService`·`CompanyProductResponse`), `ProductDraftRepository.findByProductId`, `ErrorCode.INVALID_STATUS`, `BehaviorEventService`(listed 상품만 받음), 테스트(`CompanyProductHideApiTests` 추가, `BehaviorEventApiTests`의 hidden 상품 기대값 202 → 400 `INVALID_EVENT`), README.
- 바꾸지 않은 것: 마이그레이션, 장보기 조회 SQL, 가상 주문 코드, 경로 규칙(`/company/**`는 이미 기업 전용).
- frontend: 상품 관리 화면에서 내리기 → `PATCH` 200이면 `status: hidden` 표시. 이벤트 전송이 400 `INVALID_EVENT`면 `details.eventIds`만 버리고 나머지를 다시 보낸다(내린 상품이 장바구니·화면에 남아 있던 경우). 주문은 400 `PRODUCT_NOT_LISTED` 안내.
- 수정해야 할 문서: 백엔드 API 명세서 §7(없는 상품 404 `PRODUCT_NOT_FOUND`, 확인 순서, 멱등, 본문 없음·형식별 `INVALID_STATUS`, 메시지), §9(내린 상품 이벤트는 `INVALID_EVENT`). `2026-10-29-confluence-spec-gaps.md`에 한 줄 추가했다.
- 후속 작업: `GET /company/products`(자사 상품 목록, 내린 상품 포함 여부·정렬 결정 포함), 대시보드 API가 내린 상품을 계속 조회하게 할 때 이 ADR을 참고.
- ROC-299: 상품을 내릴 때 그 상품이 후보인 진행 중 월드컵도 같은 트랜잭션에서 닫는다(`2026-11-12-world-cup-auto-close.md`). 응답·확인 순서는 바뀌지 않는다.

## 확인 필요
- 내린 상품의 재진열·재심사(§14). 지금은 하지 않는다. 열면 `INVALID_STATUS` 범위, `ProductDraft.isListed`, 승인 API의 "이미 진열 상품이 있으면 409 `CONFLICT`"를 함께 다시 본다.
- `GET /company/products`(자사 상품 목록): 이번에 만들지 않았다. 담당 Task와 응답 모양(내린 상품 포함, `productDraftId` 포함 여부)을 정해야 한다.
- 내린 상품의 대시보드 접근: FR-048은 "이미 수집된 데이터는 대시보드에서 계속 조회된다"이다. 대시보드·AI 인사이트 API를 만들 때 상품 상태로 막지 않고 소유 확인만 하는지, 수집 기간 끝을 내린 시각(`updatedAt`)으로 볼지 정한다.
  - 이벤트 트랜잭션이 상품을 읽은 뒤 커밋하기 전에 내리면, 내린 시각(`updatedAt`) 뒤에 받은 이벤트가 소수 생길 수 있다.
- 정지 기업의 상품: 기업이 정지(`company.status = suspended`)되면 진열 상품을 내릴지, 정지 기업의 남은 accessToken으로 내리기를 허용할지 정해지지 않았다. 지금은 기업 상태를 보지 않는다.
- 오류 코드 이름(`INVALID_STATUS`)과 메시지는 제안이다. ROC-14에서 확정한다.
