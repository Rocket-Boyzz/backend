# 본인 가상 주문 목록·상세는 주문 당시 스냅샷을 POST 응답 모양으로 돌려주고, 항목 순서는 position 컬럼으로 저장한다

- 상태: 확정
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-128(에픽 05-09, 프론트 ROC-40), Confluence 백엔드 API 명세서 §8(초안) · FR-049 · NFR-006 · 공통 ADR-005·ADR-009, `shopping.feature` TC-SHOP-012, [2026-11-02-virtual-order-idempotency.md](2026-11-02-virtual-order-idempotency.md)(항목 순서 대체) · [2026-10-29-virtual-order-api.md](2026-10-29-virtual-order-api.md) · [2026-10-29-role-access-rules.md](2026-10-29-role-access-rules.md) · [2026-10-29-product-draft-api.md](2026-10-29-product-draft-api.md)(임시 페이지네이션)

## 배경
API 명세서 §8은 `GET /virtual-orders`(내 주문 목록)와 `GET /virtual-orders/{virtualOrderId}`(내 주문 상세)를 두고, "본인 주문만 돌려주고 응답 항목은 `POST /virtual-orders`의 성공 응답과 같다, 목록은 `cursor`·`size`로 조회한다"고만 정했다. 오류는 403 `FORBIDDEN_ORDER`(다른 소비자의 주문)와 404 `ORDER_NOT_FOUND`(없는 주문)다.
확인 순서, 목록 정렬·크기, 탈퇴 소비자의 조회, 형식이 틀린 ID는 문서에 없다.
주문 항목에는 순서 컬럼이 없어, POST는 요청 본문 순서로 항목을 다시 정렬해 돌려줬다(ROC-126 ADR). 조회에는 요청 본문이 없어 같은 순서를 되살릴 수 없었다.
기존 `VirtualOrderStore.findOrder(orderId, consumerId)`는 SQL에 주문자 조건이 있어 "없는 주문"과 "남의 주문"을 구분하지 못했다.

## 결정

### 항목 순서: `virtualOrderItem."position"` (V5, 사용자 결정)
- `V5__virtual_order_item_position.sql`: `"position" integer not null`, `check ("position" >= 0)`, `unique ("virtualOrderId", "position")`(제약 이름 `virtualOrderItem_virtualOrderId_position_key`).
- 이미 있는 행은 주문마다 `productName, productId` 순서로 0, 1, 2…를 채운다. 주문 당시 요청 순서는 남아 있지 않기 때문이다.
- 주문을 만들 때 요청 `items` 순서대로 0부터 넣는다(`VirtualOrderStore.insertItems`).
- 응답 항목은 모두 `position` 순서다: POST 처음 응답, 같은 키 재생, GET 상세, GET 목록. POST가 요청 본문 순서로 정렬하던 코드(`inRequestOrder`)는 지웠다.
- 타입은 integer다. 한 주문의 항목은 50개까지라 smallint로도 되지만, 다른 수량 컬럼과 같은 타입을 쓰고 JDBC 매핑을 단순하게 둔다.

### `GET /api/v1/virtual-orders/{virtualOrderId}` (상세)
- 확인 순서: 역할(경로 규칙 403 `CONSUMER_ONLY`) → 소비자 상태(토큰의 소비자 행이 없으면 401 `UNAUTHORIZED`, 탈퇴 403 `ACCOUNT_WITHDRAWN`, 주문 생성과 같음) → 형식이 틀린 ID 400 `INVALID_INPUT`(`details.fields` = `[{ "field": "virtualOrderId", … }]`) → 없는 주문 404 `ORDER_NOT_FOUND` → 남의 주문 403 `FORBIDDEN_ORDER`.
  - 등록 건 API처럼 404를 403보다 먼저 본다.
  - 경로 ID는 문자열로 받아 서비스가 uuid 8-4-4-4-12 형식(대소문자 무관)을 확인한다. `@PathVariable UUID`로 받으면 형식 오류가 소비자 상태(403)보다 먼저 나가고, `UUID.fromString`이 받는 줄인 형식("1-1-1-1-1")도 통과한다.
- 소유 확인은 주문 내용을 읽기 전에 한다(ADR-009, `Ownership.requireOrderOwner`). `findConsumerId`로 주문자만 읽고, 본인 것일 때만 `findOrder`로 주문·항목을 읽는다. 403 응답의 `details`는 비어 있고 주문 ID·주문번호·상품·가격·수량을 담지 않는다.
- 응답은 POST 성공 응답과 같은 모양이다: `{ id, orderNo, purchasePath, totalAmount, payLabel, items: [{ productId, productName, presentedPrice, quantity }], createdAt }`.

### `GET /api/v1/virtual-orders?cursor=&size=` (목록)
- 토큰의 소비자 ID를 조회 조건으로만 쓴다. 본인 주문만 나온다.
- 정렬은 `createdAt desc, id desc`(keyset). 응답은 `{ items: [POST 응답과 같은 모양], nextCursor }`, 다음 페이지가 없으면 `nextCursor: null`.
- 커서는 마지막 항목의 `(createdAt, id)`를 JSON으로 만들어 base64url(패딩 없음)로 감싼 불투명 문자열이다(`VirtualOrderCursor`). 등록 건·장보기 목록과 같은 임시 형식이다.
- `size`는 기본 20, 1~100 정수. 빈 문자열은 생략과 같다. `size`·`cursor`가 틀리면 400 `INVALID_INPUT`이고 틀린 항목을 모두 `details.fields`에 담는다.
- 확인 순서: 역할 → 소비자 상태 → `cursor`·`size`.
- 조회는 두 번이다: 주문 행 `size + 1`개(다음 페이지 확인용, `VirtualOrderStore.findOrderRows`), 그리고 서비스가 페이지를 `size`개로 자른 뒤 남은 주문의 항목 한 번(`findItems`, `"virtualOrderId" = any(?)`, 주문별 `position` 순서). 더 읽은 한 행의 항목은 읽지 않고, 주문마다 항목을 읽지도 않는다(N+1 없음).
- 인덱스는 V1의 `virtualOrder_consumerId_createdAt_idx ("consumerId", "createdAt")`를 쓴다. 행 비교 `("createdAt", id) < (…)`는 이 인덱스의 조건이 되지 못해 `"createdAt" <= …`를 함께 둔다. 같은 시각 안의 id 순서는 인덱스 밖에서 정렬한다.

### 스냅샷
- 조회는 `virtualOrderItem`의 주문 당시 `productName`·`presentedPrice`·`quantity`와 `virtualOrder.totalAmount`만 읽고 `product`는 읽지 않는다. 상품을 내리거나 이름·가격이 바뀌어도 응답은 주문 때와 같다.
- 이미지·상품 링크 필드는 넣지 않는다(명세 그대로).

## 고려한 대안
- 순서 컬럼 없이 정렬 규칙(상품명·상품 ID 순)으로 고정: 마이그레이션은 없지만 POST 응답(요청 순서)과 조회 순서가 달라진다. 사용자가 `position` 추가로 정했다.
- 남의 주문도 404로 숨기기: 명세 §8이 403 `FORBIDDEN_ORDER`를 정했다. 주문 내용을 돌려주지 않는 것이 핵심이라 403 본문에 데이터가 없는지를 테스트로 고정했다.
- `findOrder(orderId, consumerId)`를 그대로 쓰기: 404와 403을 나눌 수 없다. 주문자만 먼저 읽는 `findConsumerId`를 두었다.
- 주문과 항목을 한 번에 조인해 읽기: 목록에서 페이지 크기(`limit`)를 주문 수가 아니라 항목 행 수에 걸게 되어 keyset이 복잡해진다.
- 기존 커서 클래스(`ProductDraftCursor`·`ShoppingProductCursor`) 재사용: 시각 필드 이름(`updatedAt`·`listedAt`)이 커서 JSON에 들어가 뜻이 맞지 않는다. 공통 클래스로 묶으려면 다른 패키지를 고쳐야 해서, 같은 방식의 `VirtualOrderCursor`를 따로 두었다.
- `virtualOrder ("consumerId", "createdAt", id)` 인덱스 추가: 한 소비자의 주문 수가 적고 같은 시각 주문도 드물어 V1 인덱스로 둔다.

## 영향
- 바뀌는 것
  - 새 API 2개: `GET /api/v1/virtual-orders`, `GET /api/v1/virtual-orders/{virtualOrderId}`. 새 오류 코드 `ORDER_NOT_FOUND`(404).
  - DB: `virtualOrderItem."position"` 컬럼·CHECK·UNIQUE 추가(V5). 컬럼 수 129 → 130.
  - POST 응답·재생의 항목 순서는 요청 순서 그대로다(저장 위치만 `position`으로 바뀜). V5 전에 만든 주문을 같은 키로 재생하면 항목이 `productName, productId` 순서로 나와 처음 201 본문과 순서가 다를 수 있다.
  - 코드: `VirtualOrderController`(GET 2개), `VirtualOrderService.detail`·`list`, `VirtualOrderStore.findConsumerId`·`findOrder(orderId)`·`findOrderRows`·`findItems`, `VirtualOrderCursor`, `VirtualOrderListResponse`.
  - 배포 주의: V5가 적용되면 `position` 없이 `virtualOrderItem`에 INSERT하는 옛 인스턴스(ROC-128 전 코드)는 NOT NULL 위반으로 주문이 실패한다. 옛 인스턴스를 멈춘 뒤 새 인스턴스를 기동한다(새 인스턴스가 기동할 때 Flyway가 V5를 적용).
  - V5가 도는 동안 `virtualOrderItem` 표가 잠긴다(`alter table`의 ACCESS EXCLUSIVE, 기존 행 채우기 포함). 그동안 주문 저장·조회는 기다린다. 잠금을 얻으려고 기다리는 시간은 `set local lock_timeout = '5s'`로 제한해, 넘으면 V5가 실패하고 기동도 실패한다(다시 기동하면 재시도).
- 수정해야 할 문서: Confluence 백엔드 API 명세서 §8(확인 순서 404 → 403, 형식 틀린 ID 400, 목록 정렬·크기·커서, 탈퇴 소비자 403, 항목 순서), 데이터 스키마 `virtualOrderItem`(`position` 컬럼). `2026-10-29-confluence-spec-gaps.md`에 ROC-128 행을 더했다. `docs/db-schema.html`을 고쳤고 README 링크의 게시 페이지는 다시 게시해야 한다.
- 후속 작업
  - frontend(ROC-40): 목록은 `nextCursor`를 그대로 다음 요청에 넣는다. 항목은 응답 순서대로 보여 준다. 403 `FORBIDDEN_ORDER`·404 `ORDER_NOT_FOUND`는 같은 "주문을 볼 수 없음" 화면으로 보여도 된다.
- 테스트: `VirtualOrderLookupApiTests`, `VirtualOrderItemPositionMigrationTests`, `SchemaMigrationTests`(컬럼 130개·V5), `shopping.feature` TC-SHOP-012 두 시나리오(`ShoppingSteps`).

## 확인 필요
- 목록 정렬·기본 크기·커서 형식의 공통 규칙: ROC-14에서 정하면 이 목록도 맞춘다.
- 탈퇴 소비자의 주문 조회: 지금은 주문 생성과 같이 403 `ACCOUNT_WITHDRAWN`이다. 탈퇴 뒤에도 본인 주문 내역을 볼 수 있어야 하는지 정해야 한다.
- 주문 시각과 목록 순서: `createdAt`은 앱 서버 시계(`Instant.now()`)라 인스턴스끼리 시계가 어긋나면 목록 순서가 실제 저장 순서와 다를 수 있다. 또 페이지를 넘기는 동안 커서보다 이른 시각으로 들어온(늦게 커밋됐지만 시각은 앞선) 주문은 다음 페이지에 나오지 않고 빠질 수 있다.
- 내린 상품이 든 주문 항목의 화면 표시: 응답은 스냅샷을 그대로 주지만, 그 상품의 상세 링크(`GET /products/{productId}`)는 404 `PRODUCT_NOT_FOUND`다. 화면에서 링크를 숨길지, 응답에 진열 여부를 넣을지 정해야 한다(명세에 없는 필드라 지금은 넣지 않음).
