-- 가상 주문 합계를 bigint로 넓힌다 (ROC-112 개선, 저장소 ADR 2026-10-30-virtual-order-limits)
-- 단가(product.price, integer)가 커서 합계가 int 최대(2,147,483,647)를 넘으면 저장할 수 없었다.
-- 단가 최대(int 최대) × 수량 99 × 항목 50 ≈ 1.06e13 < bigint 최대(9.22e18)이므로 bigint면 넘치지 않는다.
-- 단가 컬럼(product.price, "virtualOrderItem"."presentedPrice", "behaviorEvent"."presentedPrice")은 integer 그대로 둔다.
-- 기존 CHECK ("totalAmount" >= 0)는 타입을 바꿔도 그대로 남는다.
alter table "virtualOrder" alter column "totalAmount" type bigint;

comment on column "virtualOrder"."totalAmount" is '합계(원). 단가 × 수량의 합이라 int 범위를 넘을 수 있어 bigint';
