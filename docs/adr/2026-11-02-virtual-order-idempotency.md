# 가상 주문은 Idempotency-Key를 필수로 받아 같은 키 재요청에 처음 201을 재생하고, 구매 불가 상품은 PRODUCT_NOT_LISTED 하나로 모두 알린다

- 상태: 확정(일부 대체됨 → [2026-11-02-virtual-order-lookup.md](2026-11-02-virtual-order-lookup.md): 항목 순서는 `virtualOrderItem."position"`으로 저장, 요청 본문 순서 정렬 제거)
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-126(선행 ROC-112·ROC-114·ROC-117), Confluence 백엔드 API 명세서 §3·§8(초안) · 공통 ADR-011·ADR-012·ADR-028(제안) · AC-09 · BR-007, [2026-10-29-virtual-order-api.md](2026-10-29-virtual-order-api.md)(일부 대체) · [2026-10-29-virtual-order-purchase-event.md](2026-10-29-virtual-order-purchase-event.md)(일부 대체) · [2026-10-30-virtual-order-limits.md](2026-10-30-virtual-order-limits.md)(일부 대체: 검사 순서) · [2026-10-29-product-review-submit-approve.md](2026-10-29-product-review-submit-approve.md)(공용 멱등 기록)

## 배경
API 명세서 §8은 "같은 Idempotency-Key로 다시 요청하면 새 주문을 만들지 않고 기존 결과를 돌려준다"고 했고, 공통 ADR-028(제안)은 "같은 키로 다시 요청하면 기존 주문을 돌려주고 이벤트를 새로 만들지 않는다"고 했다.
ROC-112는 헤더를 읽지 않았고, 본문·상품 검사를 먼저 해서 상품을 내린 뒤에는 같은 키 재요청도 거부될 구조였다(`2026-10-29-virtual-order-api.md` 후속 작업).
`PRODUCT_NOT_LISTED`는 `details: {}`라 장바구니 화면이 어느 상품이 문제인지 알 수 없었다(같은 ADR 확인 필요).
여기서 "중복"은 같은 요청이 다시 전송되는 경우다. 같은 소비자가 같은 상품을 여러 번 사는 반복 구매는 문서가 허용한다(AC-09, BR-007).

## 결정

### Idempotency-Key (필수)
- `POST /api/v1/virtual-orders`는 `Idempotency-Key` 헤더가 필수다. 공용 멱등 기록(`"idempotencyRecord"`, `IdempotencyService`)을 진열 요청과 같은 방법으로 쓴다.
  - `requestType` = `virtual_order`, `resourceId` = `virtualOrder.id`. 키는 계정마다 따로라 다른 소비자가 같은 키를 써도 서로 별개의 주문이다.
  - 헤더 없음·빈 값·공백뿐·255바이트 초과·방화벽이 거부하는 문자 → 400 `INVALID_INPUT`, `details.fields` = `[{ "field": "Idempotency-Key", "reason": … }]`.
  - 컨트롤러는 `@RequestHeader`로 받지 않고 `IdempotencyService.header(request)`를 넘겨, 서비스가 소비자 상태 확인 뒤에 읽는다.
- 같은 키 + 같은 본문: 주문·항목·`virtual_purchase` 이벤트를 새로 만들지 않고 **처음 201 본문을 그대로** 돌려준다. 그 사이 상품을 내리거나 이름·가격이 바뀌어도 같다.
  - 예외: V5(ROC-128) 전에 만든 주문을 같은 키로 재생하면 항목이 `productName, productId` 순서(V5가 채운 `position`)로 나와 처음 201 본문과 항목 순서가 다를 수 있다([2026-11-02-virtual-order-lookup.md](2026-11-02-virtual-order-lookup.md)).
  - 응답은 DB의 주문(`virtualOrder`)과 항목 스냅샷(`virtualOrderItem.productName`·`presentedPrice`·`quantity`)으로 만든다. 첫 요청의 응답도 같은 방법(저장한 행을 다시 읽음)으로 만들어 두 응답이 어긋나지 않게 했다.
  - `virtualOrderItem`에는 순서 컬럼이 없다. 응답 항목은 요청 순서이고, 같은 키의 재요청은 요청 해시가 같아 항목 순서도 같으므로 요청 본문의 순서로 항목을 정렬한다. 마이그레이션은 추가하지 않았다. → ROC-128에서 `position` 컬럼(V5)으로 대체: [2026-11-02-virtual-order-lookup.md](2026-11-02-virtual-order-lookup.md)
  - 이벤트는 `execute`의 action 안에서만 기록되므로 재생 때는 기록하지 않는다(공통 ADR-028 결정 4).
- 같은 키 + 다른 본문: 409 `CONFLICT`(details 없음). 본문 형식이 틀린 경우도 해시가 다르면 409다.
- 다른 키 + 같은 본문: 반복 구매로 보고 새 주문을 만든다. 반복 구매는 제한하지 않는다.
- 업무 오류(`INVALID_INPUT`·`INVALID_QUANTITY`·`PRODUCT_NOT_LISTED`, 저장 중 500)가 나면 주문·항목·이벤트와 함께 멱등 기록도 롤백된다. **실패한 키로 고친 본문을 다시 보내면 새 요청으로 실행해 201이다**(409가 아님). 처음 요청이 아무것도 만들지 않았으므로 돌려줄 "기존 결과"가 없기 때문이다(진열 요청의 `NO_REVISION` 뒤 재요청과 같은 규칙). `VirtualOrderApiTests.failedKeyCanBeRetriedWithFixedBody`가 이 동작을 고정한다.
- 같은 키의 동시 요청: `IdempotencyService`의 advisory lock(계정·종류·키)으로 줄 세운다. 뒤 요청은 앞 요청이 커밋한 기록을 읽어 재생하므로 주문은 1건이다.

### 요청 해시 정규화 (`VirtualOrderRequestHash`)
`IdempotencyService.hash("POST", "/api/v1/virtual-orders", 정규화한 본문 JSON)`. 정규화한 본문은 서버가 읽는 값만 고정 순서로 담은 JSON 한 줄이다.

```json
{"purchasePath":"cart","items":[{"productId":"<소문자 uuid>","quantity":2}],"payLabel":"내일페이"}
```

| 항목 | 규칙 |
|---|---|
| 필드 | `purchasePath`, `items[{productId, quantity}]`, `payLabel`만, 이 순서. 본문의 필드 순서와 서버가 무시하는 필드(`price`·`totalAmount`·`consumerId`·`productName` 등)는 해시에 들어가지 않는다 |
| `productId` | uuid(8-4-4-4-12) 형식이면 소문자로. 검증기도 대소문자를 무시하고 같은 상품으로 본다. 형식이 아니면 그대로 |
| `quantity` | 받은 JSON 값 그대로(`2`와 `"2"`, `2.0`은 다르다). 빠진 값과 `null`은 같다 |
| `items` 순서 | 그대로. 응답 항목 순서가 요청 순서라 순서가 다르면 다른 요청이다 |
| `payLabel` | 그대로. 빠진 값과 `null`은 같고(둘 다 NULL로 저장) 빈 문자열은 다르다 |
| `items`·항목이 `null` | JSON `null`로 담는다. 형식 오류가 있는 본문도 해시를 만들고, 검사는 그 뒤에 한다 |

- 값을 JSON으로 쓰므로 값 안의 줄바꿈·따옴표가 필드 경계와 섞이지 않는다.
- JSON으로 읽을 수 없는 본문(`{` 등)은 컨트롤러에 오기 전에 Spring이 400 `INVALID_INPUT`으로 거부한다(기존 동작). 이 경우만 헤더 검사보다 먼저다.

### 구매 불가 상품
- 명세대로 400 `PRODUCT_NOT_LISTED` 하나로 처리한다. 없는 상품과 진열 중이 아닌(`status`가 `listed`가 아닌) 상품을 구분하지 않는다.
- `details`는 `{ "productIds": [...] }`. 문제 상품 ID를 **요청 순서대로 모두** 담는다. 값은 소문자 uuid 문자열이다(대문자로 보내도 소문자로 돌려줌). 하나라도 있으면 주문 전체를 거부하고 아무것도 저장하지 않는다.

### 검사 순서
역할(경로 규칙 403 `CONSUMER_ONLY`, 서비스 이중 확인 403 `FORBIDDEN`) → 소비자 상태(401 `UNAUTHORIZED`, 403 `ACCOUNT_WITHDRAWN`) → 헤더(400 `INVALID_INPUT`) → 같은 키 재생(다른 본문이면 409 `CONFLICT`) → `INVALID_INPUT` → `INVALID_QUANTITY` → `PRODUCT_NOT_LISTED`.
- 본문·상품 검사는 `IdempotencyService.execute`의 action 안에서 한다. 그래서 재생이 상품 상태보다 먼저다.
- 소비자 상태가 헤더보다 먼저인 이유: 진열 요청이 소유 확인을 헤더보다 먼저 하는 것과 같다. 계정 자체가 쓸 수 없으면 헤더를 고쳐도 소용이 없다.

### 상품 행 잠금: 주문은 명시적으로 잠그지 않는다(외래 키의 `FOR KEY SHARE`만)
- 주문은 상품 행을 `SELECT … FOR SHARE`·`FOR UPDATE`로 잠그지 않는다. 진열 상태는 잠금 없는 `SELECT`로 읽고, READ COMMITTED에서 읽은 시점의 상태로 판단한다.
- 주문이 상품 행에 잡는 잠금은 `virtualOrderItem`·`behaviorEvent` INSERT의 외래 키 검사(`productId` → `product`)가 거는 `FOR KEY SHARE`뿐이다.
- 상품 내리기(ROC-131, [2026-11-02-product-hide.md](2026-11-02-product-hide.md))는 상품 행을 `ProductRepository.findByIdForUpdate`(PESSIMISTIC_WRITE, PostgreSQL에서는 `FOR NO KEY UPDATE`)로 잠근 뒤 `status = hidden`으로 바꾼다.
  - `FOR KEY SHARE`와 `FOR NO KEY UPDATE`는 서로 충돌하지 않는다. 그래서 주문과 내리기는 서로 막지 않고 교착도 생기지 않는다.
  - 같은 이유로 이 외래 키 잠금은 `IdempotencyService`의 잠금 순서 규칙(action 안에서 기존 행을 새로 잠그지 않음)이 막으려는 교착을 만들지 않는다. 상품 행에 `FOR UPDATE`(키 변경·삭제)를 거는 경로가 생기면 다시 본다.
- **내리기 응답 뒤에 커밋되는 주문·`virtual_purchase`가 생길 수 있고, 이를 허용한다.** 주문이 상품을 `listed`로 읽은 뒤 커밋하기 전에 내리기가 커밋되면, 그 주문은 내리기 응답 뒤에 커밋된다. 주문은 읽은 시점(내리기 전)의 진열 상태로 받은 것으로 본다. 상품 행은 지우지 않고 상태로만 바꾸므로 외래 키는 깨지지 않는다.
- 명시적 잠금을 넣지 않은 이유
  - 잠그려면 `execute` 전(잠금 순서 규칙)에, 아직 검사하지 않은 본문에서 상품 ID를 뽑아 잠가야 한다. 형식 오류·상한 초과 본문의 처리가 검사 단계와 두 번 생긴다.
  - `FOR SHARE`는 내리기의 `FOR NO KEY UPDATE`와 충돌해, 내리기가 진행 중인 주문을 기다리고 인기 상품의 주문마다 상품 행 잠금이 걸린다. 행동 이벤트 수집도 같은 이유로 잠그지 않았다(ROC-131 ADR).
  - 같은 키 중복 방지는 advisory lock이 이미 맡는다.
- 다시 볼 조건: 상품을 내릴 때 그 시점까지의 주문·이벤트를 읽어 고정하는 처리(예: 내린 시점의 지표 스냅샷)가 생기거나, "내리기 뒤에 커밋된 주문은 없다"를 보장해야 하면 `execute` 전에 상품 행을 **상품 id 오름차순으로 `SELECT … FOR SHARE`** 한다(교착을 막으려고 순서를 고정).

## 고려한 대안
- 헤더를 선택으로 두고 없으면 매번 새 주문: 재전송 중복을 막지 못한다. 프론트가 이미 주문마다 키를 보내므로 필수로 했다(사용자 결정).
- 응답 본문 전체를 멱등 기록에 저장(`responseBody jsonb`): 마이그레이션이 필요하고 응답 모양이 바뀌면 옛 기록이 맞지 않는다. 주문·항목 스냅샷으로 처음 응답을 다시 만들 수 있어 `resourceId`만 쓴다.
- 재생 응답을 현재 상품 상태로 다시 계산: 상품을 내리면 같은 키 재요청이 400이 되어 "같은 키 → 같은 결과"(ADR-012)와 어긋난다.
- 항목 순서 컬럼(`position`) 추가: 마이그레이션이 필요하다. 같은 키의 재요청은 항목 순서가 같은 본문이므로 요청 순서로 되살릴 수 있어 두지 않았다. 주문 조회(ROC-128)가 순서를 요구하면 그때 정한다. → ROC-128에서 position으로 대체: [2026-11-02-virtual-order-lookup.md](2026-11-02-virtual-order-lookup.md)
- 요청 해시에 원문 바이트를 그대로: 필드 순서·공백·무시하는 필드만 달라도 409가 되어, 같은 주문을 다시 보낸 클라이언트가 실패한다.
- 실패한 키를 기록해 두고 다시 오면 409: 처음 요청이 아무것도 만들지 않았는데 키를 버려야 하고, 진열 요청의 규칙과도 달라진다.
- 없는 상품은 404, 내린 상품만 400 등으로 나누기: 명세 §8이 "진열되지 않은 상품" 하나로 정했다. 409로 바꾸지도 않았다(사용자 결정).
- `details.productIds`에 첫 번째 상품만: 장바구니에서 여러 상품을 한 번에 빼야 해 모두 담았다.

## 영향
- 바뀌는 것
  - `POST /api/v1/virtual-orders`: 헤더 필수(없으면 400), 같은 키 재생·409, `PRODUCT_NOT_LISTED`의 `details.productIds`, 검사 순서.
  - 코드: `VirtualOrderController`(헤더 공급자 전달), `VirtualOrderService.place(account, request, keyHeader)`, 새 `VirtualOrderRequestHash`, `VirtualOrderStore.findOrder`.
  - 대체하는 결정: `2026-10-29-virtual-order-api.md`의 "Idempotency-Key 헤더를 읽지 않는다"·검사 순서·`PRODUCT_NOT_LISTED` `details: {}`, `2026-10-29-virtual-order-purchase-event.md`의 후속 작업(재생 때 이벤트를 다시 기록하지 않는 순서).
- 수정해야 할 문서: Confluence 백엔드 API 명세서 §3(가상 주문 헤더 필수·요청 해시 정규화), §8(헤더 필수, 400 `INVALID_INPUT`·409 `CONFLICT` 오류 행, `PRODUCT_NOT_LISTED` `details.productIds`, 검사 순서). `2026-10-29-confluence-spec-gaps.md`에 ROC-126 행을 더했다.
- 후속 작업
  - frontend: 주문마다 새 키(예: `order-{uuid}`, ASCII)를 만들고, 응답을 못 받아 다시 보낼 때만 같은 키를 쓴다. 400 `PRODUCT_NOT_LISTED`는 `details.productIds`로 장바구니에서 해당 상품을 표시한다. 409 `CONFLICT`는 키를 다른 본문에 다시 쓴 오류다.
  - ROC-128(주문 조회): `VirtualOrderStore.findOrder`를 쓸 수 있다. 항목 순서를 정해야 한다. → [2026-11-02-virtual-order-lookup.md](2026-11-02-virtual-order-lookup.md)에서 `position`으로 정함
  - ROC-131(상품 내리기, [2026-11-02-product-hide.md](2026-11-02-product-hide.md)): 위 "다시 볼 조건"에 해당하면 주문에 상품 행 잠금을 넣는다.
- 테스트: `VirtualOrderApiTests`(ROC-126 묶음)·`VirtualOrderRollbackTests`·`VirtualOrderRequestHashTests`로 확인한다. `shopping.feature` TC-SHOP-016 연결 코드는 주문마다 새 키를 보낸다. `event.feature` TC-EVT-003 "같은 Idempotency-Key로 주문을 다시 요청해도 가상 구매 이벤트는 다시 저장되지 않는다"는 같은 키·같은 본문 재요청이 201이고 주문·`virtual_purchase` 이벤트가 1건인지 확인한다(`EventSteps`).

## 확인 필요
- Idempotency-Key 유효 기간: 지금은 만료·삭제하지 않는다(진열 요청과 같음). 기간을 정하면 만료 뒤 같은 키를 새 요청으로 볼지, 오래된 기록을 지울지 함께 정한다.
- 같은 키 다른 본문의 409 `CONFLICT` 유지 여부: 422나 전용 코드로 바꿀지 ROC-14에서 정한다.
- 주문 `createdAt`(앱 서버 시계 `Instant.now()`)과 내리기의 상품 `updatedAt`(DB `clock_timestamp()`)은 시계가 달라, 두 시각을 비교해 "내린 뒤 주문"을 가리면 시계 차이만큼 어긋날 수 있다.
- 공통 ADR-028이 "제안" 상태다. 결정 4(재요청은 기존 주문, 이벤트 새로 만들지 않음)가 바뀌면 다시 본다.
