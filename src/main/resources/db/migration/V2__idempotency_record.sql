-- 멱등 요청 기록 (ROC-114, 공통 ADR-012, 저장소 ADR 2026-10-29-product-review-submit-approve)
-- Idempotency-Key 헤더를 받는 쓰기 요청(진열 요청, 가상 주문)이 함께 쓴다. 같은 계정·종류·키로 다시 요청하면
-- 새로 실행하지 않고 처음 만든 자원(resourceId)으로 같은 결과를 돌려준다.
-- 이름은 camelCase·표 단수형(ADR-004), 기본 키 uuid gen_random_uuid()(ADR-005), 상태값은 text + CHECK(ADR-006).
-- resourceId는 요청 종류마다 다른 표를 가리키므로(다형) 외래 키를 두지 않는다.
-- 유효 기간은 문서에 없어 만료·삭제 규칙을 두지 않는다(ADR 확인 필요).
create table "idempotencyRecord" (
  id                       uuid default gen_random_uuid() primary key,
  "accountId"              uuid not null,
  "accountRole"            text not null check ("accountRole" in ('consumer','company','operator')),
  "requestType"            text not null check ("requestType" in ('product_submit','virtual_order')),
  "idempotencyKey"         text not null check (char_length("idempotencyKey") between 1 and 255),
  "requestHash"            text not null,
  "resourceId"             uuid not null,
  "createdAt"              timestamptz default now() not null,
  unique ("accountId", "requestType", "idempotencyKey")
);

comment on table "idempotencyRecord" is '멱등 요청 기록 — Idempotency-Key 헤더를 받는 쓰기 요청(진열 요청·가상 주문)의 처리 결과. 같은 계정·종류·키의 재요청은 새로 실행하지 않고 resourceId로 처음 결과를 돌려준다.';
comment on column "idempotencyRecord".id is '기록 ID';
comment on column "idempotencyRecord"."accountId" is '요청한 계정(토큰의 계정 ID). 역할마다 다른 표라 외래 키 없음';
comment on column "idempotencyRecord"."accountRole" is '요청한 계정의 역할';
comment on column "idempotencyRecord"."requestType" is '요청 종류: 진열 요청 / 가상 주문';
comment on column "idempotencyRecord"."idempotencyKey" is '클라이언트가 보낸 Idempotency-Key 헤더 값(1~255자)';
comment on column "idempotencyRecord"."requestHash" is '요청 대상·본문의 SHA-256(hex). 같은 키로 다른 요청을 보내면 409';
comment on column "idempotencyRecord"."resourceId" is '처음 요청이 만든 자원. 진열 요청은 productReview.id, 가상 주문은 virtualOrder.id';
comment on column "idempotencyRecord"."createdAt" is '처음 처리한 시각';
