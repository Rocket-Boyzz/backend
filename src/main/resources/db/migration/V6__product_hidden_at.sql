-- 상품을 내린 시각 "hiddenAt"을 더한다 (ROC-178, 저장소 ADR 2026-11-02-product-hidden-at, 지표 정의 ROC-157 3.1절)
-- 상품 지표 API의 운영 기간 끝은 진열 중이면 오늘, 내린 상품이면 이 시각의 Asia/Seoul 날짜다.
-- 내리기(ROC-131)는 status·updatedAt·hiddenAt을 같은 시각으로 함께 바꾼다. 다시 진열하는 경로가 생기면 hiddenAt을 NULL로 되돌린다.
-- 이미 내린 상품은 내린 시각을 따로 남기지 않았다. 진열된 상품의 내용은 수정하지 않고 updatedAt을 바꾸는 것은 내리기뿐이라
-- updatedAt을 내린 시각으로 채운다.
-- 배포 주의: 이 마이그레이션 뒤에는 hidden이면 hiddenAt이 있어야 한다(CHECK). hiddenAt을 모르는 옛 인스턴스가 내리기를 하면
-- 제약 위반으로 실패하므로, 옛 인스턴스를 멈춘 뒤 새 인스턴스를 띄운다.
-- 컬럼 추가·채우기·제약 추가 동안 product가 잠긴다(ACCESS EXCLUSIVE, 장보기 조회·주문·이벤트 수집이 기다림).
-- 진행 중인 트랜잭션 때문에 잠금을 오래 기다리지 않도록 상한을 둔다. 넘으면 이 마이그레이션이 실패하고 다시 기동해 재시도한다.
-- set local은 이 마이그레이션 트랜잭션에만 적용된다(Flyway는 PostgreSQL 마이그레이션을 트랜잭션 안에서 실행).
set local lock_timeout = '5s';

alter table product add column "hiddenAt" timestamptz;

update product set "hiddenAt" = "updatedAt" where status = 'hidden';

-- 진열 상태와 내린 시각이 늘 함께 가게 한다: hidden이면 값이 있고, listed면 NULL이다.
alter table product add constraint "product_hiddenAt_check" check ((status = 'hidden') = ("hiddenAt" is not null));

comment on column product."hiddenAt" is '내린 시각. 진열 중이면 NULL. 지표 운영 기간의 끝(Asia/Seoul 날짜)이다. V6 전에 내린 상품은 updatedAt으로 채웠다';
