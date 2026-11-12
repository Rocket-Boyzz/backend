-- 월드컵은 기업만 만든다: "worldCup"에서 "organizerType"을 없애고 "companyId"를 NOT NULL로 바꾼다
-- (ROC-316, ROC-286 최신 Jira 본문, 저장소 ADR 2026-11-12-world-cup-company-only).
-- V13은 운영자 월드컵과 기업 월드컵이 한 표를 쓰게 "organizerType"('operator','company')과 NULL 허용 "companyId", 둘의 짝 CHECK
-- ("worldCup_companyId_check")를 넣었다. 그런데 ROC-286 최신 본문은 월드컵을 기업만 만들고 "companyId"를 필수 FK로 정했다.
-- V13은 이미 develop·dev DB에 적용됐으므로 고치지 않고 이 파일로 맞춘다.
-- 바뀌는 것: "organizerType" 컬럼과 그 CHECK("worldCup_organizerType_check")·짝 CHECK("worldCup_companyId_check")를 없애고,
--   "companyId"를 NOT NULL로 한다. 외래 키("worldCup_companyId_fkey")·열린/닫힌 짝 CHECK("worldCup_closedAt_check")·인덱스 2개는 그대로다.
-- 기존 데이터: 행을 고치거나 지우지 않는다. 운영진 월드컵("companyId" is null)이 하나라도 있으면 그 수를 알리며 실패하고 V14에 머문다
--   (Flyway는 PostgreSQL 마이그레이션을 트랜잭션 안에서 실행하므로 바뀐 것이 없다).
--   지우지 않는 까닭: 운영진 월드컵을 만드는 경로가 없어(기업 월드컵 등록만 있다) dev에도 없을 것으로 보지만, 있다면 후보
--   ("worldCupCandidate")와 우승 결과("worldCupResult", 복합 외래 키)가 매달려 있을 수 있어 자동 삭제는 소비자 결과를 지우는 일이 된다.
--   그런 행이 있으면 사람이 보고 지운 뒤(결과 → 후보 → 월드컵 순) 다시 기동한다.
--   찾기: select id, title, status, "createdAt" from "worldCup" where "companyId" is null;
-- 배포 주의: V15 뒤에는 옛(V13~V14) 코드가 기동하지 못한다. 옛 코드의 WorldCup 엔티티가 "organizerType"을 매핑하고 ddl-auto=validate가
--   기동 때 컬럼이 없다고 막기 때문이다(이미 떠 있는 옛 인스턴스는 월드컵 등록 insert만 실패하고 목록·내리기·랭킹·소비자 쿼리는
--   이 컬럼을 읽지 않아 계속 동작한다). 배포 순서는 옛 인스턴스를 먼저 내리고 새 인스턴스를 올린다.
--   V15는 되돌릴 수 없다(지운 컬럼과 값은 복구되지 않는다). 앱만 이전 버전으로 롤백하면 컬럼이 없어 기동하지 못하므로 롤백은
--   V16으로 "organizerType" 컬럼을 다시 더하거나 DB를 복구해서 한다.
-- 검사와 변경을 같은 잠금 안에서 하려고 "worldCup"을 ACCESS EXCLUSIVE로 먼저 잠근다. 검사 뒤 변경 전에 운영진 월드컵 행이 끼어드는 일이
--   없다. 표가 작아 짧지만 잠금을 오래 기다리지 않도록 상한을 둔다(V9·V11과 같다).
set local lock_timeout = '5s';
lock table "worldCup" in access exclusive mode;

do $$
declare
  operator_cups integer;
begin
  select count(*) into operator_cups from "worldCup" where "companyId" is null;
  if operator_cups > 0 then
    raise exception 'V15: "worldCup"."companyId" must be set on every row before this migration (operatorWorldCups=%). Operator world cups are no longer supported; delete them (results, candidates, then world cups) after checking them; rows were not changed.',
      operator_cups;
  end if;
end $$;

-- 짝 CHECK는 "organizerType"을 가리키므로 컬럼보다 먼저 없앤다. 컬럼을 없애면 "worldCup_organizerType_check"도 함께 없어진다.
alter table "worldCup" drop constraint "worldCup_companyId_check";
alter table "worldCup" drop column "organizerType";
alter table "worldCup" alter column "companyId" set not null;

comment on table "worldCup" is '월드컵 [Must] — 월드컵은 기업만 만든다. 후보 상품은 "worldCupCandidate"에 8개를 둔다. 후보가 자사 상품인지는 서비스가 확인한다.';
comment on column "worldCup"."companyId" is '주최 기업(필수). 월드컵은 기업만 만든다';
