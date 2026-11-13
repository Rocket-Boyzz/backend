-- 카테고리 49개(식품 → 카테고리 5개 → 세부 카테고리 43개)와 네이버 쇼핑 분야 코드를 넣는다
-- (ROC-228, ROC-155 남은 할 일, 공통 ADR-032 결정 2[제안], 저장소 ADR 2026-11-06-category-seed).
-- 원본: product_preprocessing_data_v2/category.csv(ROC-155에서 네이버 쇼핑 카테고리로 만든 목록. 네이버 4단계는 세부 카테고리로 올림).
--   2026-11-06 데이터랩 쇼핑인사이트(API Hub)로 49개 코드 모두 실제 조회해 주별 데이터가 오는 것을 확인했다.
-- 새 환경에서는 마이그레이션만으로 같은 카테고리 트리가 생긴다. 이미 카테고리가 있는 환경(손으로 넣은 로컬·dev)도 실패하지 않게
--   네이버 코드를 기준으로 맞춘다(V11의 UNIQUE가 선행).
--   - 같은 코드가 있으면: 새로 넣지 않고 이름·상위(코드로 찾은 행)·단계·정렬·단위만 CSV에 맞춘다. id와 isOpen(운영자가 바꾸는 값)은 그대로 둔다.
--   - 없으면: CSV의 id로 넣는다(기존 상품 적재 데이터가 이 id를 쓴다). 그 id를 다른 카테고리가 이미 쓰고 있으면 새 id를 받는다.
--     상위는 id가 아니라 코드로 찾으므로 id가 달라도 트리는 같다. isOpen은 true(기본값).
--   - 목록에 없는 기존 카테고리는 지우거나 바꾸지 않는다.
--   - 같은 상위 아래 같은 이름인데 코드가 다른 기존 행이 있으면 ("parentCategoryId", name) UNIQUE에 걸려 실패하고 V11에 머문다
--     (트랜잭션이라 바뀐 것이 없다). 그 행의 코드를 확인한 뒤 다시 기동한다.
-- 끝나면 id 시퀀스를 가장 큰 id 뒤로 맞춰, 이후 새 카테고리가 시드 id와 겹치지 않게 한다.
-- 카테고리를 바꿀 때는 이 파일을 고치지 않고 새 버전 파일을 추가한다(ADR-032).
set local lock_timeout = '5s';

create temporary table category_seed (
  id                       integer not null,
  parent_code              text,
  depth                    smallint not null,
  name                     text not null,
  code                     text not null,
  sort_order               smallint not null,
  amount_unit              text not null
) on commit drop;

insert into category_seed (id, parent_code, depth, name, code, sort_order, amount_unit) values
  (1, null, 1, '식품', '50000006', 0, 'g'),
  (2, '50000006', 2, '냉동/간편조리식품', '50000026', 0, 'g'),
  (3, '50000006', 2, '스낵/과자', '50022619', 1, 'g'),
  (4, '50000006', 2, '라면/면류', '50013960', 2, 'g'),
  (5, '50000006', 2, '밀키트', '50014240', 3, 'g'),
  (6, '50000006', 2, '아이스크림/빙수', '50023159', 4, 'g'),
  (7, '50000026', 3, '피자', '50001867', 0, 'g'),
  (8, '50000026', 3, '핫도그', '50001868', 1, 'g'),
  (9, '50000026', 3, '햄버거', '50001869', 2, 'g'),
  (10, '50000026', 3, '만두/딤섬', '50001871', 3, 'g'),
  (11, '50000026', 3, '샐러드', '50001873', 4, 'g'),
  (12, '50000026', 3, '어묵', '50001874', 5, 'g'),
  (13, '50000026', 3, '튀김류', '50001877', 6, 'g'),
  (14, '50000026', 3, '도시락', '50006199', 7, 'g'),
  (15, '50000026', 3, '떡볶이', '50012340', 8, 'g'),
  (16, '50000026', 3, '카레/짜장', '50012302', 9, 'g'),
  (17, '50000026', 3, '함박/미트볼', '50012360', 10, 'g'),
  (18, '50000026', 3, '맛살/게살', '50012380', 11, 'g'),
  (19, '50000026', 3, '누룽지', '50012400', 12, 'g'),
  (20, '50000026', 3, '스프', '50012303', 13, 'g'),
  (21, '50000026', 3, '죽', '50012440', 14, 'g'),
  (22, '50000026', 3, '라이스페이퍼', '50017122', 15, 'g'),
  (23, '50000026', 3, '묵', '50018480', 16, 'g'),
  (24, '50000026', 3, '동그랑땡/완자', '50018500', 17, 'g'),
  (25, '50000026', 3, '기타냉동/간편조리식품', '50001878', 18, 'g'),
  (26, '50022619', 3, '일반스낵', '50022500', 0, 'g'),
  (27, '50022619', 3, '파이/케익', '50022659', 1, 'g'),
  (28, '50022619', 3, '쿠키/비스킷', '50022679', 2, 'g'),
  (29, '50022619', 3, '과자/쿠키세트', '50022699', 3, 'g'),
  (30, '50022619', 3, '팝콘/강냉이류', '50022719', 4, 'g'),
  (31, '50022619', 3, '기타과자', '50022739', 5, 'g'),
  (32, '50022619', 3, '가공안주류', '50022660', 6, 'g'),
  (33, '50022619', 3, '그래놀라', '50022759', 7, 'g'),
  (34, '50022619', 3, '시리얼바', '50022779', 8, 'g'),
  (35, '50022619', 3, '단백질바', '50022760', 9, 'g'),
  (36, '50022619', 3, '후레이크', '50022680', 10, 'g'),
  (37, '50022619', 3, '기타시리얼', '50022799', 11, 'g'),
  (38, '50013960', 3, '봉지라면', '50013941', 0, 'g'),
  (39, '50013960', 3, '컵라면', '50014000', 1, 'g'),
  (50, '50014240', 3, '밥/죽', '50014260', 0, 'g'),
  (51, '50014240', 3, '찌개/국', '50013821', 1, 'g'),
  (52, '50014240', 3, '면/파스타', '50014201', 2, 'g'),
  (53, '50014240', 3, '구이', '50013781', 3, 'g'),
  (54, '50014240', 3, '볶음/튀김', '50014280', 4, 'g'),
  (55, '50014240', 3, '조림/찜', '50014101', 5, 'g'),
  (56, '50014240', 3, '간식/디저트', '50014001', 6, 'g'),
  (57, '50014240', 3, '세트요리', '50014042', 7, 'g'),
  (58, '50023159', 3, '아이스크림', '50023080', 0, 'ml'),
  (59, '50023159', 3, '빙수/기타재료', '50022982', 1, 'g');

do $$
declare
  d smallint;
begin
  for d in 1..3 loop
    -- 1) 같은 코드가 이미 있으면 맞춘다(id·isOpen은 그대로)
    update category c
       set "parentCategoryId" = p.id, depth = s.depth, name = s.name, "sortOrder" = s.sort_order,
           "amountUnit" = s.amount_unit
      from category_seed s
      left join category p on p."naverCategoryCode" = s.parent_code
     where s.depth = d and c."naverCategoryCode" = s.code;

    -- 2) 없으면 CSV id로 넣는다(그 id가 비어 있을 때)
    insert into category (id, "parentCategoryId", depth, name, "naverCategoryCode", "sortOrder", "amountUnit")
    overriding system value
    select s.id, p.id, s.depth, s.name, s.code, s.sort_order, s.amount_unit
      from category_seed s
      left join category p on p."naverCategoryCode" = s.parent_code
     where s.depth = d
       and not exists (select 1 from category c where c."naverCategoryCode" = s.code)
       and not exists (select 1 from category c where c.id = s.id);

    -- 3) CSV id를 다른 카테고리가 쓰고 있으면 새 id로 넣는다. 시퀀스가 이미 넣은 id와 겹치지 않게 먼저 맞춘다.
    perform setval(pg_get_serial_sequence('category', 'id'), (select coalesce(max(id), 1) from category));
    insert into category ("parentCategoryId", depth, name, "naverCategoryCode", "sortOrder", "amountUnit")
    select p.id, s.depth, s.name, s.code, s.sort_order, s.amount_unit
      from category_seed s
      left join category p on p."naverCategoryCode" = s.parent_code
     where s.depth = d
       and not exists (select 1 from category c where c."naverCategoryCode" = s.code);
  end loop;

  perform setval(pg_get_serial_sequence('category', 'id'), (select coalesce(max(id), 1) from category));
end $$;
