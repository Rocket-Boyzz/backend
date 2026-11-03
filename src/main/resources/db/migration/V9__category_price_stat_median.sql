-- 카테고리 가격 참고 통계에 100g(ml)당 가격 중앙값 "medianPrice"를 더하고, 가격 칸의 뜻을 100g(ml)당 분위수로 바꾼다
-- (ROC-123, 저장소 ADR 2026-11-03-category-price-stats, ai docs/data/category-price-stat.md 3절·5절, 공통 ADR-035[제안]·ADR-041).
-- 산식 버전 v1-per100-median-iqr: 표본 상품마다 100g(ml)당 가격 = price * 100.0 / totalAmount(반올림하지 않음)을 구하고,
--   medianPrice = percentile_cont(0.5), refLowPrice = percentile_cont(0.25), refHighPrice = percentile_cont(0.75)(선형 보간),
--   avgPrice = 평균(참고용으로 저장만). 네 값만 ::numeric 뒤 round()로 원 단위 정수(0.5는 올림)로 만든다.
-- refLowPrice·refHighPrice는 ai 문서 SQL이 쓰는 이름이라 그대로 두고 뜻만 바꾼다. API 응답 이름은 p25Price·p75Price다.
-- 상태와 가격 칸: ok면 네 가격이 모두 있고, insufficient(표본 5개 미만)면 네 가격이 모두 NULL이다. V1 CHECK는 avgPrice 하나만 봤다.
-- 순서 CHECK: refLowPrice <= medianPrice <= refHighPrice. 분위수는 비율이 커지면 줄지 않고, 반올림도 순서를 뒤집지 않는다.
--   평균은 범위 밖일 수 있어(ai 문서 3절 스프 예시) 순서 CHECK에 넣지 않는다.
-- V9 전에는 이 표에 쓰는 코드가 없다(backend·ai·적재 스크립트 모두, 2026-11-03 확인). 행이 있다면 사람이 V1 방식으로 넣은 것이고,
--   가격 칸이 모두 NULL인 insufficient 행만 통과한다. ok 행(medianPrice 없음)이나 가격 칸이 하나라도 든 insufficient 행은
--   새 CHECK에 걸려 이 마이그레이션이 실패하고 V8에 머문다(트랜잭션이라 바뀐 것이 없다).
--   그런 행이 있으면 지우지 말고 어떻게 넣은 행인지 확인한 뒤 진행한다.
-- 배포 주의: 옛 인스턴스는 이 표를 읽거나 쓰지 않으므로 함께 떠 있어도 실패하지 않는다.
-- 컬럼·제약 추가 동안 "categoryPriceStat"이 잠긴다(ACCESS EXCLUSIVE). 진행 중인 트랜잭션 때문에 잠금을 오래 기다리지 않도록 상한을 둔다.
-- 넘으면 이 마이그레이션이 실패하고 다시 기동해 재시도한다.
-- set local은 이 마이그레이션 트랜잭션에만 적용된다(Flyway는 PostgreSQL 마이그레이션을 트랜잭션 안에서 실행).
set local lock_timeout = '5s';

alter table "categoryPriceStat" add column "medianPrice" integer;

-- V1의 이름 없는 표 CHECK ((status = 'ok') = ("avgPrice" is not null)). 두 컬럼을 보는 CHECK라 PostgreSQL이 "<표>_check"로 이름 지었다.
alter table "categoryPriceStat" drop constraint "categoryPriceStat_check";

alter table "categoryPriceStat" add constraint "categoryPriceStat_prices_check" check (
  (status = 'ok' and num_nonnulls("medianPrice", "refLowPrice", "refHighPrice", "avgPrice") = 4)
  or (status = 'insufficient' and num_nonnulls("medianPrice", "refLowPrice", "refHighPrice", "avgPrice") = 0)
);
alter table "categoryPriceStat" add constraint "categoryPriceStat_price_order_check"
  check ("refLowPrice" <= "medianPrice" and "medianPrice" <= "refHighPrice");

comment on table "categoryPriceStat" is '세부 카테고리 가격 통계 [Must] — 서버가 계산한 100g(ml)당 가격 기준 중앙값·25~75% 분위수 스냅샷. 상품 등록 가격 참고와 대시보드 가격 위치에 쓴다. 조회할 때 백엔드가 계산해 가장 최근 행과 결과가 다르면 새 행을 넣고 이전 행은 지우지 않는다(가장 최근 computedAt, 같으면 id가 큰 행이 현재 값). 표본 상품 목록을 함께 저장해 같은 표본으로 재계산·대조한다.';
comment on column "categoryPriceStat"."sampleCount" is '표본 상품 수(진열 중인 기존 상품 중 전체 중량이 있고 단위가 카테고리 단위와 같은 것). 0일 수 있다';
comment on column "categoryPriceStat"."medianPrice" is '100g(ml)당 가격의 중앙값(50% 분위수, 원 단위 반올림). 기준값. 표본 부족(insufficient)이면 NULL';
comment on column "categoryPriceStat"."avgPrice" is '100g(ml)당 가격의 평균(원 단위 반올림). 참고용으로 저장만 하고 화면·계산에는 쓰지 않는다. 표본 부족이면 NULL';
comment on column "categoryPriceStat"."refLowPrice" is '100g(ml)당 가격의 25% 분위수(원 단위 반올림). 참고 범위 아래쪽, API 응답 p25Price. 표본 부족이면 NULL';
comment on column "categoryPriceStat"."refHighPrice" is '100g(ml)당 가격의 75% 분위수(원 단위 반올림). 참고 범위 위쪽, API 응답 p75Price. 표본 부족이면 NULL';
comment on column "categoryPriceStat"."sampleProductIds" is '계산에 쓴 상품 ID 목록(id 순서). 표본 부족이어도 채운다';
comment on column "categoryPriceStat"."methodVersion" is '산식 버전. v1-per100-median-iqr = 100g(ml)당 가격의 중앙값·25%·75% 분위수(선형 보간)와 평균, 표본 5개 미만이면 insufficient';
comment on column "categoryPriceStat".status is '정상(ok, 표본 5개 이상) / 표본 부족(insufficient)';
comment on column "categoryPriceStat"."computedAt" is '이 결과를 처음 계산해 저장한 시각(통계 기준 시점, 화면 표시). 다음 조회에서 결과가 같으면 이 행과 시각을 그대로 쓴다';
