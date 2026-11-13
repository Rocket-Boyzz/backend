# 가상 주문은 items를 50개까지 받고, 합계는 long(bigint)으로 저장한다

- 상태: 일부 대체됨(검사 순서 → [2026-11-02-virtual-order-idempotency.md](2026-11-02-virtual-order-idempotency.md))
- 날짜: 2026-10-30
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-112(개선), 코드 리뷰 보고서 ROC-112 medium 2건, Confluence 백엔드 API 명세서 §8 · 데이터 스키마 `virtualOrder` · 공통 ADR-005, `2026-10-29-virtual-order-api.md`(일부 대체)

## 배경
`2026-10-29-virtual-order-api.md`는 `items` 개수 상한을 두지 않았고, 합계 int 초과와 바인드 변수 한도를 "확인 필요"로 남겼다.
코드 리뷰에서 두 경우 모두 500 `INTERNAL_ERROR`가 나는 것을 확인했다.

- 합계: `VirtualOrderService`가 `Math.addExact`·`multiplyExact`를 int로 계산해 단가가 큰 상품을 많이 사면 `ArithmeticException`이 났다.
- 항목 수: `VirtualOrderStore.findListedProducts`의 `in (:ids)`가 항목마다 바인드 변수를 펼쳐 65,535개를 넘으면 PostgreSQL 오류가 났다.

API 명세서 §8은 `totalAmount`의 타입·범위와 `items` 상한을 정하지 않았고(예시 4500뿐), 공통 ADR-005는 "금액은 원 단위 정수"만 정했다.

## 결정
- 합계는 long으로 계산하고 저장한다. 21억 원 이상도 정상 주문으로 저장하고 응답한다(거부하지 않는다).
  - V3 마이그레이션(`V3__virtual_order_total_amount_bigint.sql`)으로 `"virtualOrder"."totalAmount"`를 integer → bigint로 바꾼다. CHECK(`>= 0`)는 유지한다.
  - `VirtualOrderService` 합계, `VirtualOrderStore.insertOrder`의 인자, `VirtualOrderResponse.totalAmount`를 long으로 바꾼다. 계산은 long `Math.multiplyExact`·`addExact`.
  - 단가(`product.price`, `"virtualOrderItem"."presentedPrice"`, `"behaviorEvent"."presentedPrice"`)는 integer 그대로 둔다.
  - 범위 근거: 단가 최대 2,147,483,647 × 수량 99 × 항목 50 ≈ 1.06 × 10^13 < long 최대 ≈ 9.22 × 10^18.
- `items`는 50개까지 받는다(`VirtualOrderRequestValidator.MAX_ITEMS`).
  - 51개 이상이면 400 `INVALID_INPUT`, `details.fields`에 `{ field: "items", reason: "한 번에 50개 상품까지 주문할 수 있습니다." }`. 기존 형식 오류와 같은 방식이고, 다른 필드(`purchasePath`·`payLabel`) 오류와 함께 모아 알려 준다.
  - 개수는 배열 길이로 센다(`null` 원소 포함). 상한을 넘으면 항목을 하나씩 검사하지 않는다. 항목별 오류를 수십 개 늘어놓지 않기 위해서다.
  - 검사 순서는 그대로다: 역할 → 소비자 상태 → `INVALID_INPUT`(상한 포함) → `INVALID_QUANTITY` → `PRODUCT_NOT_LISTED`.
- 상품 조회는 `where id = any(?)`로 uuid 배열 하나를 넘긴다. 행동 이벤트의 상품 확인(`BehaviorEventService`)과 같은 방식이다. 상한 50개로 한도에 닿지 않지만, 조회 자체가 개수에 따라 실패하지 않게 한다.

## 고려한 대안
- 합계가 int 최대를 넘으면 400으로 거부: 정상 가상 주문을 막게 되어 제외(사용자 결정).
- 합계를 문자열·BigDecimal로: 금액은 원 단위 정수(ADR-005)이고 long으로 충분해 제외.
- 단가 컬럼까지 bigint로: 단가는 int 범위 안이고 이벤트·상품 표까지 바뀌어 범위가 커져 제외.
- `items` 상한 없이 조회만 `any`로: 요청 하나로 매우 많은 행을 넣을 수 있어 제외.
- 상한을 넘을 때 항목별 검사도 함께: 51개 이상의 오류가 한 번에 나올 수 있어 제외.

## 영향
- 바뀌는 것: `virtualOrder.totalAmount` bigint(V3), `POST /api/v1/virtual-orders`의 `items` 51개 이상 400 `INVALID_INPUT`, 응답 `totalAmount`는 int 범위를 넘는 정수일 수 있음
- 수정해야 할 문서: Confluence 데이터 스키마 `virtualOrder.totalAmount`(integer → bigint), 백엔드 API 명세서 §8(`items` 최대 50개, `totalAmount` 범위). 이 저장소의 `docs/db-schema.html`·README는 함께 고쳤다.
- 후속 작업: 프론트 장바구니에서 50개 초과 담기 제한 여부(프론트 확인 필요)

## 확인 필요
- 프론트가 `totalAmount`를 JavaScript number로 다루면 2^53을 넘는 값은 정밀도를 잃는다. 이 결정의 최대값(약 1.06 × 10^13)은 2^53(약 9.0 × 10^15) 안이라 지금은 문제가 없다.
