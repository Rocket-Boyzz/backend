-- 가격 평가 표 "priceRating" (ROC-314, 저장소 ADR 2026-11-12-price-rating, FR-028·SCR-012).
-- 소비자가 마이페이지 주문 카드에서, 주문에 든 테스트 상품(upcoming)의 가격이 비싼지·적당한지·싼지 한 번 평가한다.
-- 한 번 제출한 평가는 고치지 않고 다시 받지 않는다. 행동 이벤트("behaviorEvent")에 넣지 않고 새 표로 둔다
-- (price_rating 이벤트는 TC-EVT-002대로 계속 거절한다).
--
-- 번호가 V17인 이유: develop의 마이그레이션이 V16(ROC-303, 대표 이미지 생성 기록)까지이고 V15는 ROC-316(월드컵 기업 전용)이다.
-- 작업 시점(2026-11-12)에 마이그레이션을 바꾸는 열린 PR은 없어 바로 다음 번호를 쓴다.
--
-- 이름은 camelCase·표 단수형(ADR-004), 시각은 timestamptz·필수값 NOT NULL(ADR-005), 종류 값은 text + CHECK snake_case(ADR-006).
-- 새 표만 만들어 기존 행·잠금 문제는 없고, 옛 인스턴스는 이 표를 읽거나 쓰지 않으므로 함께 떠 있어도 실패하지 않는다.
-- 주문 품목의 평가를 가리키는 외래 키라 주문 품목이 지워질 때(주문 삭제 cascade)는 평가가 남지 않도록 on delete cascade다.

create table "priceRating" (
  "virtualOrderId"         uuid not null,
  "productId"              uuid not null,
  rating                   text not null check (rating in ('expensive','fair','cheap')),
  "createdAt"              timestamptz default now() not null,
  primary key ("virtualOrderId", "productId")
);
alter table "priceRating" add constraint "priceRating_virtualOrderId_productId_fkey"
  foreign key ("virtualOrderId", "productId") references "virtualOrderItem" ("virtualOrderId", "productId") on delete cascade;

-- ===== 표·컬럼 설명 =====
comment on table "priceRating" is '가격 평가 [Should] — 소비자가 주문한 테스트 상품의 가격을 비싸다·적당하다·싸다로 평가한 결과. 주문 품목(주문+상품) 한 쌍에 한 번만 저장하고 고치지 않는다. 기존 상품(existing)은 평가하지 않는다(서비스가 검사). 행동 이벤트("behaviorEvent")에는 넣지 않는다.';
comment on column "priceRating"."virtualOrderId" is '평가한 주문. (virtualOrderId, productId) 복합 기본 키·외래 키의 일부';
comment on column "priceRating"."productId" is '평가한 상품. 그 주문의 품목이어야 한다(복합 외래 키)';
comment on column "priceRating".rating is '평가: 비싸다 / 적당하다 / 싸다';
comment on column "priceRating"."createdAt" is '평가를 저장한 서버 시각';
