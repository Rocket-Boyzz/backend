-- 상품 월드컵 표 3개: "worldCup"(월드컵)·"worldCupCandidate"(후보 상품)·"worldCupResult"(우승 결과)
-- (ROC-286, 공통 ADR-070[제안, 2026-11-12], 저장소 ADR 2026-11-12-world-cup-schema).
-- 운영자나 기업이 월드컵을 열고 후보 상품 8개를 고르면, 소비자가 후보끼리 대결해 우승 상품 하나를 고른다.
-- 대결 과정(후보 순서·라운드 크기·대결 선택)은 서버에 저장하지 않고 우승 결과만 남긴다(ADR-070). 랭킹은 이 표를 집계해 만든다.
-- 이름은 camelCase·표 단수형(ADR-004), 기본 키 uuid gen_random_uuid()·시각 timestamptz·필수값 NOT NULL(ADR-005),
-- 상태값은 text + CHECK snake_case(ADR-006).
-- 새 표만 만들어 기존 행·잠금 문제는 없고, 옛 인스턴스는 이 표를 읽거나 쓰지 않으므로 함께 떠 있어도 실패하지 않는다.

-- 월드컵 [Must] 운영자 월드컵과 기업 월드컵이 한 표를 쓴다. 기업 월드컵은 그 기업의 상품만 후보가 되는데,
-- 후보가 자사 상품인지는 서비스가 확인한다(DB는 후보의 주최자를 비교하지 않는다).
-- 제목은 앞뒤 공백을 뺀 1~30자, 설명은 없거나 40자 이하다. 공백만 있는 제목은 서비스가 막고 DB는 길이만 본다.
create table "worldCup" (
  id                       uuid default gen_random_uuid() primary key,
  title                    text not null check (char_length(title) between 1 and 30),
  description              text check (char_length(description) <= 40),
  "organizerType"          text not null check ("organizerType" in ('operator','company')),
  "companyId"              uuid,
  status                   text default 'open' not null check (status in ('open','closed')),
  "createdAt"              timestamptz default now() not null,
  "closedAt"               timestamptz
);
-- 기업 월드컵이면 기업이 있고, 운영자 월드컵이면 기업이 없다.
alter table "worldCup" add constraint "worldCup_companyId_check"
  check (("organizerType" = 'company' and "companyId" is not null) or ("organizerType" = 'operator' and "companyId" is null));
-- 열려 있으면 닫은 시각이 없고, 닫혔으면 있다.
alter table "worldCup" add constraint "worldCup_closedAt_check"
  check ((status = 'open' and "closedAt" is null) or (status = 'closed' and "closedAt" is not null));
alter table "worldCup" add constraint "worldCup_companyId_fkey" foreign key ("companyId") references company (id);
-- 소비자 목록: 열린 월드컵을 최신순으로(같은 시각이면 id 내림차순으로 정렬을 고정해 커서가 안정적이게 한다).
create index "worldCup_status_createdAt_id_idx" on "worldCup" (status, "createdAt" desc, id desc);
-- 기업 목록: 그 기업의 월드컵을 최신순으로.
create index "worldCup_companyId_createdAt_id_idx" on "worldCup" ("companyId", "createdAt" desc, id desc);

-- 월드컵 후보 상품 [Must] 월드컵 하나에 후보 상품이 정확히 8개다. 8개인지는 서비스가 만들 때 검사하고 DB는 강제하지 않는다.
-- 행 수는 CHECK로 표현할 수 없고, 트리거로 막으면 월드컵과 후보를 한 트랜잭션에 넣는 순서에 얽매이기 때문이다.
-- 후보의 순서는 저장하지 않는다(ADR-070). 같은 상품은 한 월드컵에 한 번만 들어간다.
create table "worldCupCandidate" (
  "worldCupId"             uuid not null,
  "productId"              uuid not null,
  primary key ("worldCupId", "productId")
);
alter table "worldCupCandidate" add constraint "worldCupCandidate_worldCupId_fkey" foreign key ("worldCupId") references "worldCup" (id);
alter table "worldCupCandidate" add constraint "worldCupCandidate_productId_fkey" foreign key ("productId") references product (id);
-- 상품이 내려가면 그 상품이 든 월드컵을 찾는다(ROC-299). 기본 키는 worldCupId가 앞이라 productId로는 찾지 못한다.
create index "worldCupCandidate_productId_idx" on "worldCupCandidate" ("productId");

-- 월드컵 우승 결과 [Must] 소비자가 월드컵을 마치고 고른 우승 상품. 행동 이벤트처럼 추가만 하고 고치지 않는다.
-- id는 브라우저가 만들고 같은 ID는 한 번만 저장한다. ageGroup·gender는 서버가 그때 프로필에서 채워 두어(behaviorEvent와 같은 값·같은 CHECK)
-- 나중에 프로필이 바뀌거나 탈퇴해도 집계가 변하지 않고, 기업에는 집계 단위만 준다.
-- 같은 소비자가 같은 월드컵을 다시 해서 결과를 여러 번 남길 수 있다(소비자·월드컵 UNIQUE 없음).
-- 우승 상품은 그 월드컵의 후보여야 하므로 (worldCupId, winnerProductId)가 후보 표의 기본 키를 가리키는 복합 외래 키로 강제한다.
-- 이 외래 키가 월드컵과 상품의 존재도 함께 보장하므로 worldCupId·winnerProductId 각각의 외래 키는 따로 두지 않는다.
create table "worldCupResult" (
  id                       uuid primary key,
  "worldCupId"             uuid not null,
  "consumerId"             uuid not null,
  "winnerProductId"        uuid not null,
  "ageGroup"               text not null check ("ageGroup" in ('10대','20대','30대','40대','50대+')),
  gender                   text not null check (gender in ('여','남')),
  "occurredAt"             timestamptz not null,
  "receivedAt"             timestamptz default now() not null
);
alter table "worldCupResult" add constraint "worldCupResult_consumerId_fkey" foreign key ("consumerId") references consumer (id);
alter table "worldCupResult" add constraint "worldCupResult_worldCupId_winnerProductId_fkey"
  foreign key ("worldCupId", "winnerProductId") references "worldCupCandidate" ("worldCupId", "productId");
-- 랭킹 집계: 월드컵마다 우승 상품별 횟수를 센다.
create index "worldCupResult_worldCupId_winnerProductId_idx" on "worldCupResult" ("worldCupId", "winnerProductId");

-- ===== 표·컬럼 설명 =====
comment on table "worldCup" is '월드컵 [Must] — 운영자 월드컵과 기업 월드컵이 한 표를 쓴다. 후보 상품은 "worldCupCandidate"에 8개를 둔다. 기업 월드컵의 후보가 자사 상품인지는 서비스가 확인한다.';
comment on column "worldCup".id is '월드컵 ID';
comment on column "worldCup".title is '제목. 앞뒤 공백을 뺀 1~30자(공백만 있는 제목은 서비스가 막는다)';
comment on column "worldCup".description is '설명. 없거나 40자 이하';
comment on column "worldCup"."organizerType" is '주최자 종류: 운영자 / 기업';
comment on column "worldCup"."companyId" is '주최 기업. 기업 월드컵이면 필수, 운영자 월드컵이면 NULL';
comment on column "worldCup".status is '진행 중 / 닫힘';
comment on column "worldCup"."createdAt" is '만든 시각';
comment on column "worldCup"."closedAt" is '닫은 시각. 진행 중이면 NULL, 닫혔으면 필수';
comment on table "worldCupCandidate" is '월드컵 후보 상품 [Must] — 월드컵 하나에 후보 정확히 8개(서비스가 검사, DB는 강제하지 않음). 후보의 순서는 저장하지 않는다.';
comment on column "worldCupCandidate"."worldCupId" is '월드컵';
comment on column "worldCupCandidate"."productId" is '후보 상품. 같은 상품은 한 월드컵에 한 번만 들어간다';
comment on table "worldCupResult" is '월드컵 우승 결과 [Must] — 소비자가 월드컵을 마치고 고른 우승 상품. 추가만 하고 고치지 않는다. id는 브라우저가 만들고 같은 ID는 한 번만 저장한다. 랭킹은 이 표를 집계해 만든다.';
comment on column "worldCupResult".id is '결과 고유 ID. 클라이언트가 만들고, 같은 ID로 다시 보내면 무시한다';
comment on column "worldCupResult"."worldCupId" is '월드컵. (worldCupId, winnerProductId) 복합 외래 키의 일부';
comment on column "worldCupResult"."consumerId" is '월드컵을 한 소비자(로그인 필수). 소비자 외래 키라 기업·운영자 결과는 저장되지 않는다';
comment on column "worldCupResult"."winnerProductId" is '우승 상품. 그 월드컵의 후보여야 한다(복합 외래 키)';
comment on column "worldCupResult"."ageGroup" is '서버가 프로필에서 채운 연령대 5구간(behaviorEvent와 같은 값)';
comment on column "worldCupResult".gender is '서버가 프로필에서 채운 성별(behaviorEvent와 같은 값)';
comment on column "worldCupResult"."occurredAt" is '우승을 고른 시각(브라우저)';
comment on column "worldCupResult"."receivedAt" is '서버 수신 시각';
