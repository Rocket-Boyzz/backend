-- 카테고리 네이버 코드 "naverCategoryCode"를 비우거나 겹칠 수 없게 한다
-- (ROC-227, 공통 ADR-032 결정 1[제안], 저장소 ADR 2026-11-06-category-naver-code-constraint).
-- 카테고리는 이름이 아니라 네이버 코드로 찾는다: 1차 분석 후보·네이버 트렌드 조회·기존 상품 적재·코드 기준 upsert.
-- 코드가 없으면 그 카테고리가 1차 분석 후보에서 조용히 빠지고, 겹치면 AI 접수가 400이 되거나 적재 대상이 모호해진다.
-- 제약: NOT NULL, UNIQUE("category_naverCategoryCode_key", on conflict ("naverCategoryCode")에 쓴다),
--   앞뒤 공백을 지운 값이 빈 문자열이면 안 됨("category_naverCategoryCode_check").
-- 기존 데이터: 행을 고치지 않는다. 코드가 없거나(NULL·공백) 겹치는 행이 하나라도 있으면 그 수를 알리며 실패하고
--   V10에 머문다(Flyway는 PostgreSQL 마이그레이션을 트랜잭션 안에서 실행하므로 바뀐 것이 없다).
--   그런 행이 있으면 지우지 말고 올바른 네이버 코드를 채운 뒤 다시 기동한다.
--   찾기: select id, name, "naverCategoryCode" from category where "naverCategoryCode" is null or btrim("naverCategoryCode") = '';
--         select "naverCategoryCode", count(*) from category group by 1 having count(*) > 1;
-- 배포 주의: V11 뒤에는 옛 인스턴스도 코드 없는 카테고리를 넣을 수 없다. backend 코드는 카테고리를 넣지 않으므로
--   (적재 스크립트·마이그레이션만 넣는다) 옛 인스턴스가 함께 떠 있어도 실패하지 않는다.
-- 제약 추가 동안 category가 잠긴다(ACCESS EXCLUSIVE). 잠금을 오래 기다리지 않도록 상한을 둔다(V9와 같다).
set local lock_timeout = '5s';

do $$
declare
  missing integer;
  duplicated integer;
begin
  select count(*) into missing
    from category
   where "naverCategoryCode" is null or btrim("naverCategoryCode") = '';
  select count(*) into duplicated
    from (select "naverCategoryCode" from category
           where "naverCategoryCode" is not null
           group by "naverCategoryCode" having count(*) > 1) d;
  if missing > 0 or duplicated > 0 then
    raise exception 'V11: category."naverCategoryCode" must be set and unique before this migration (missing=%, duplicated=%). Fill in the correct naver codes; rows were not changed.',
      missing, duplicated;
  end if;
end $$;

alter table category alter column "naverCategoryCode" set not null;
alter table category add constraint "category_naverCategoryCode_key" unique ("naverCategoryCode");
alter table category add constraint "category_naverCategoryCode_check" check (btrim("naverCategoryCode") <> '');

comment on column category."naverCategoryCode" is '네이버 쇼핑 분야 코드(데이터랩 쇼핑인사이트 category). 카테고리를 찾는 키라 비울 수 없고 겹칠 수 없다(V11, ADR-032). 1차 분석 후보·네이버 트렌드 조회·기존 상품 적재·코드 기준 upsert에 쓴다';
