-- 가상 주문 항목에 순서 컬럼을 더한다 (ROC-128, 저장소 ADR 2026-11-02-virtual-order-lookup)
-- 주문 응답(POST 처음 응답·같은 키 재생·GET 상세·GET 목록)의 items는 이 순서로 돌려준다. 새 주문은 요청 본문의 items 순서로 0부터 넣는다.
-- 이미 저장된 항목은 주문 당시 요청 순서를 알 수 없어, 주문마다 productName, productId 순서로 0, 1, 2…를 채운다.
-- 한 주문의 항목은 50개까지라(2026-10-30-virtual-order-limits) integer로 충분하다. 다른 수량 컬럼과 같은 타입을 쓴다.
-- 컬럼 추가·채우기·제약 추가 동안 "virtualOrderItem"이 잠긴다(ACCESS EXCLUSIVE, 주문 저장·조회가 기다림).
-- 진행 중인 트랜잭션 때문에 잠금을 오래 기다리지 않도록 상한을 둔다. 넘으면 이 마이그레이션이 실패하고 다시 기동해 재시도한다.
-- set local은 이 마이그레이션 트랜잭션에만 적용된다(Flyway는 PostgreSQL 마이그레이션을 트랜잭션 안에서 실행).
set local lock_timeout = '5s';

alter table "virtualOrderItem" add column "position" integer;

update "virtualOrderItem" i
set "position" = r."position"
from (
  select "virtualOrderId", "productId",
    (row_number() over (partition by "virtualOrderId" order by "productName", "productId") - 1)::integer as "position"
  from "virtualOrderItem"
) r
where i."virtualOrderId" = r."virtualOrderId" and i."productId" = r."productId";

alter table "virtualOrderItem" alter column "position" set not null;
alter table "virtualOrderItem" add constraint "virtualOrderItem_position_check" check ("position" >= 0);
-- 같은 주문 안에서 순서가 겹치지 않게 한다. 이 제약의 인덱스가 주문별 항목을 순서대로 읽는 조회에도 쓰인다.
alter table "virtualOrderItem" add constraint "virtualOrderItem_virtualOrderId_position_key" unique ("virtualOrderId", "position");

comment on column "virtualOrderItem"."position" is '주문 안의 항목 순서(0부터, 요청 items 순서). V5 전 항목은 productName, productId 순서로 채웠다';
