# 가상 주문은 주문 저장과 같은 트랜잭션에서 품목마다 virtual_purchase 이벤트를 기록한다

- 상태: 확정(일부 대체됨 → [2026-11-02-virtual-order-idempotency.md](2026-11-02-virtual-order-idempotency.md): 같은 키 재요청은 이벤트를 다시 기록하지 않고 처음 응답을 재생)
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-117(선행 ROC-112·ROC-115·ROC-116, 후속 ROC-126), 공통 ADR-028(제안)·ADR-015, Confluence 백엔드 API 명세서 §8·§9, QA 이슈 #58, [2026-10-29-virtual-order-api.md](2026-10-29-virtual-order-api.md)(ROC-112)

## 배경
공통 ADR-028은 구매 이벤트를 브라우저가 아니라 가상 주문 API가 주문 저장과 같은 트랜잭션에서 기록하기로 했다(결정 1). `POST /events`는 `virtual_purchase`를 거절한다(결정 2, ROC-115 구현).
ROC-112(가상 주문 API)는 주문만 저장하고 이벤트 기록을 ROC-117로 넘겼다. 구매 기록과 구매 이벤트가 어긋나지 않게 하려면, 두 저장의 값 출처와 실패 처리를 정해야 했다.

## 결정
- 기록 위치: `VirtualOrderService.place`가 `virtualOrder`·`virtualOrderItem`을 넣은 직후, 같은 트랜잭션에서 주문 항목마다 `virtual_purchase` 1건을 `BehaviorEventRecorder`로 넣는다. 둘은 함께 저장되거나 함께 롤백된다.
- 값 출처(공통 ADR-028 결정 3)

  | 컬럼 | 값 |
  |---|---|
  | `id` | 서버가 만든 UUID(`UUID.randomUUID()`) |
  | `productId`·`presentedPrice`·`quantity` | 그 주문 항목 |
  | `categoryId` | 주문 시점 상품의 `categoryId` |
  | `virtualOrderId` | 이 주문의 id |
  | `occurredAt`·`receivedAt` | 주문 `createdAt`(서버 시계, 마이크로초) |
  | `consumerId`·`ageGroup`·`gender` | 토큰의 계정과 그 소비자 행의 프로필 |

- 진열 상품 조회: `VirtualOrderStore`가 진열 상품을 읽을 때 `id, name, price`에 더해 `categoryId`도 읽는다. 엔티티 없이 JDBC로 읽는 방식은 ROC-112와 같다.
- receivedAt: `BehaviorEventRecorder`에 `record(events, receivedAt)` 오버로드를 추가하고, 주문은 `createdAt`을 넘긴다.
  - 기존 `record(events)`는 receivedAt 열을 넣지 않아 DB 기본값 `now()`(트랜잭션 시작 시각)를 쓴다. `POST /events` 같은 기존 호출부는 바꾸지 않는다.
  - 지정한 receivedAt은 occurredAt처럼 마이크로초로 잘라 저장한다. 드라이버·DB가 반올림하지 않도록 서버가 먼저 자르고, 주문 `createdAt`이 이미 마이크로초라 값이 그대로 같다. `null`은 받지 않는다.
- 실패 처리
  - 이벤트 저장이 실패하면 예외가 주문 트랜잭션까지 올라가 500 `INTERNAL_ERROR`로 주문·항목·이벤트가 모두 롤백된다.
  - 저장 결과에 `duplicates`가 있으면 건너뛰지 않고 500으로 주문 전체를 롤백한다. 서버가 새로 만든 UUID라 일어나지 않아야 하지만, 건너뛰면 그 품목의 이벤트가 없는 주문이 되어 구매 기록과 이벤트가 어긋난다.
- 저장기의 부르는 쪽 조건은 주문 트랜잭션이 지킨다.
  - 격리 수준: 기본값 READ COMMITTED
  - 전파: REQUIRED로 합류
  - 외래 키·CHECK: 소비자 행, 진열 상품, 그 상품의 카테고리, 방금 넣은 주문을 쓰고, 가격은 `product.price`(> 0), 수량은 1~99 검사를 통과한 값이다.
  - 소유: 주문을 이 소비자로 방금 넣었으므로 맞다.
- 주문이 거부되면(`PRODUCT_NOT_LISTED`·`INVALID_QUANTITY`·`INVALID_INPUT`·`ACCOUNT_WITHDRAWN` 등) 저장 전에 끝나므로 이벤트도 없다.

## 고려한 대안
- `NewBehaviorEvent`에 receivedAt 필드 추가: 공유 record의 시그니처가 바뀌어 ROC-115 호출부와 테스트를 함께 고쳐야 해서 제외.
- 주문 `createdAt`을 DB `now()`로 정함: 계약은 그대로지만 ROC-112 ADR의 createdAt 결정(잠금 전 `Instant.now()`)을 바꾸게 되어 제외.
- receivedAt을 DB 기본값으로 둠: 트랜잭션 시작 시각이라 주문 `createdAt`보다 몇 밀리초 앞서고 시계도 달라, 공통 ADR-028 결정 3과 어긋나 제외.
- duplicates를 건너뛰거나 id를 다시 만들어 재시도: 건너뛰면 구매 기록과 이벤트가 어긋나고, 재시도는 일어나지 않을 경우를 위해 코드만 늘어 제외.

## 영향
- 바뀌는 것
  - `POST /api/v1/virtual-orders` 성공 시 품목마다 `behaviorEvent` 1행이 생긴다.
  - `BehaviorEventRecorder`에 `record(events, receivedAt)`가 생긴다.
  - ROC-112 ADR의 "`product`의 `id, name, price`만 읽는다"에 `categoryId`가 더해진다(그 ADR의 상태를 일부 대체됨으로 표시).
- 후속 작업: ROC-126(Idempotency-Key)은 공통 ADR-028 결정 4에 따라, 같은 키로 다시 요청하면 기존 주문을 돌려주고 이벤트를 새로 만들지 않는다. 처음 응답을 재생할 때 구매 이벤트 기록이 다시 실행되지 않도록 순서를 맞춘다.
  - ROC-126에서 구현: 이벤트 기록은 `IdempotencyService.execute`의 action 안에서만 실행된다([2026-11-02-virtual-order-idempotency.md](2026-11-02-virtual-order-idempotency.md)).
- 테스트: TC 시나리오 없음. `VirtualOrderApiTests`·`VirtualOrderRollbackTests`·`JdbcBehaviorEventRecorderTests`로 확인한다.

## 확인 필요
- `event.feature` TC-EVT-001 Outline의 `virtual_purchase` 행(`@todo`)은 브라우저가 구매 이벤트를 보내는 것으로 적혀 있어 공통 ADR-028과 충돌한다. `.feature`는 고치지 않았고 QA 이슈 #58 답변을 기다린다.
