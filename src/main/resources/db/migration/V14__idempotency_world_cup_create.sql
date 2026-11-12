-- 멱등 요청 종류에 기업 월드컵 등록('world_cup_create')을 더한다 (ROC-287, 저장소 ADR 2026-11-12-company-world-cup-api, 공통 ADR-070 제안).
-- V2 원본은 고치지 않고 requestType CHECK를 새 값 목록으로 바꾼다. 이름은 PostgreSQL이 V2의 컬럼 CHECK에 붙인
-- "idempotencyRecord_requestType_check"를 그대로 쓴다(SchemaMigrationTests가 이 이름으로 위반을 확인한다).
-- 배포 주의: 새 값은 이 마이그레이션 뒤에만 저장된다. 새 인스턴스가 먼저 떠서 world_cup_create를 쓰기 전에 마이그레이션이 끝나므로(Flyway가
-- 기동 때 먼저 실행) 문제없다. 옛 인스턴스는 이 값을 쓰지 않아 함께 떠 있어도 실패하지 않는다. 기록이 적은 표라 CHECK 재검사는 짧다.
alter table "idempotencyRecord" drop constraint "idempotencyRecord_requestType_check";
alter table "idempotencyRecord" add constraint "idempotencyRecord_requestType_check"
  check ("requestType" in ('product_submit','virtual_order','world_cup_create'));

comment on table "idempotencyRecord" is '멱등 요청 기록 — Idempotency-Key 헤더를 받는 쓰기 요청(진열 요청·가상 주문·기업 월드컵 등록)의 처리 결과. 같은 계정·종류·키의 재요청은 새로 실행하지 않고 resourceId로 처음 결과를 돌려준다.';
comment on column "idempotencyRecord"."requestType" is '요청 종류: 진열 요청 / 가상 주문 / 기업 월드컵 등록';
comment on column "idempotencyRecord"."resourceId" is '처음 요청이 만든 자원. 진열 요청은 productReview.id, 가상 주문은 virtualOrder.id, 기업 월드컵 등록은 worldCup.id';
