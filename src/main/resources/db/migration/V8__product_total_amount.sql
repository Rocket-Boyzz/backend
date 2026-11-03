-- 상품 전체 중량 "totalAmount"과 그 단위 "amountUnit"을 더한다
-- (ROC-180, 저장소 ADR 2026-11-03-product-total-amount, Jira ROC-159 댓글 2026-11-02, ai docs/data/category-price-stat.md 5절).
-- 카테고리 가격 참고 통계는 100g(ml)당 가격 = 판매 가격 ÷ 전체 중량 × 100으로 비교한다. 묶음은 합계다(120g×5 → 600).
-- category."amountUnit"은 세부 카테고리의 단위다. 아이스크림(네이버 코드 50023080)만 ml이고 나머지는 g이다.
--   아이스크림 행이 아직 없으면(카테고리 시드 전) update는 아무것도 바꾸지 않는다. 뒤에 들어오는 시드가 단위를 함께 넣는다.
-- productRevision·product의 두 컬럼은 NULL을 허용한다. V8 전 수정본과 기존 상품(existing)에는 값이 없을 수 있고,
-- 통계는 "totalAmount" IS NOT NULL인 상품만 쓴다. 두 컬럼은 함께 있거나 함께 없다(짝 CHECK).
-- 이름 "totalAmount"은 "virtualOrder"."totalAmount"(주문 합계, 원)와 같지만 표가 달라 그대로 쓴다(사용자 결정).
-- 배포 주의: 기존 컬럼을 바꾸지 않고 NULL 허용 컬럼만 더하므로 옛 인스턴스가 수정본 저장·승인을 해도 실패하지 않는다(새 컬럼은 NULL).
--   다만 옛 인스턴스가 저장한 수정본은 새 인스턴스의 진열 요청에서 400 REQUIRED_FIELD_MISSING(totalAmount)이 되어 다시 저장해야 하고,
--   옛 인스턴스가 승인한 상품은 totalAmount가 NULL로 남는다. 옛 인스턴스를 멈춘 뒤 새 인스턴스를 띄우면 생기지 않는다.
-- 컬럼 추가·채우기·제약 추가 동안 category·"productRevision"·product가 잠긴다(ACCESS EXCLUSIVE, 카테고리 조회·수정본 저장·장보기 조회가 기다림).
-- 진행 중인 트랜잭션 때문에 잠금을 오래 기다리지 않도록 상한을 둔다. 넘으면 이 마이그레이션이 실패하고 다시 기동해 재시도한다.
-- set local은 이 마이그레이션 트랜잭션에만 적용된다(Flyway는 PostgreSQL 마이그레이션을 트랜잭션 안에서 실행).
set local lock_timeout = '5s';

alter table category add column "amountUnit" text not null default 'g';
alter table category add constraint "category_amountUnit_check" check ("amountUnit" in ('g', 'ml'));

update category set "amountUnit" = 'ml' where "naverCategoryCode" = '50023080';

alter table "productRevision" add column "totalAmount" numeric(10, 2);
alter table "productRevision" add column "amountUnit" text;
alter table "productRevision" add constraint "productRevision_totalAmount_check" check ("totalAmount" > 0);
alter table "productRevision" add constraint "productRevision_amountUnit_check" check ("amountUnit" in ('g', 'ml'));
alter table "productRevision" add constraint "productRevision_totalAmount_amountUnit_check"
  check (("totalAmount" is null) = ("amountUnit" is null));

alter table product add column "totalAmount" numeric(10, 2);
alter table product add column "amountUnit" text;
alter table product add constraint "product_totalAmount_check" check ("totalAmount" > 0);
alter table product add constraint "product_amountUnit_check" check ("amountUnit" in ('g', 'ml'));
alter table product add constraint "product_totalAmount_amountUnit_check"
  check (("totalAmount" is null) = ("amountUnit" is null));

comment on column category."amountUnit" is '세부 카테고리의 중량 단위 g / ml. 상품 전체 중량(totalAmount)의 단위이고, 가격 참고 통계는 100g(ml)당 가격으로 비교한다. 아이스크림(50023080)만 ml';
comment on column "productRevision"."totalAmount" is '상품 전체 중량(화면 "전체 중량", 수정본 저장 때 필수). 0보다 크고 소수 둘째 자리까지. 묶음은 합계(120g×5 → 600). V8 전 수정본은 NULL이라 다시 저장해야 진열 요청할 수 있다';
comment on column "productRevision"."amountUnit" is '전체 중량의 단위 g / ml. 기업이 고르지 않고 저장할 때 고른 세부 카테고리의 category.amountUnit을 복사한다. totalAmount와 함께 있거나 함께 없다';
comment on column product."totalAmount" is '상품 전체 중량. 묶음은 합계(120g×5 → 600). 테스트 상품은 승인 때 수정본 값을 옮기고, 기존 상품은 적재할 때 상품명의 용량 표기에서 채운다. 없으면 NULL이고 가격 참고 통계 표본에서 빠진다';
comment on column product."amountUnit" is '전체 중량의 단위 g / ml(카테고리 단위). totalAmount와 함께 있거나 함께 없다';
comment on table "productRevision" is '상품 페이지 수정본 [Must] — 저장할 때마다 새 행을 추가하는 불변 기록. 1차 분석 결과(카테고리·키워드)는 프론트가 가지고 있다가 이 화면에 채워 넣는다. 승인되면 price·description·keywords·totalAmount·amountUnit이 product의 같은 이름 컬럼이 된다(keyFeatures는 옮기지 않는다). 승인된 등록 건에는 수정본을 더 저장하지 않는다(진열 중 수정 없음).';
