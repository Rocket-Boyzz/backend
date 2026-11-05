-- AI 인사이트 완료 결과 (ROC-203, 공통 ADR-053, 저장소 ADR 2026-11-05-insight-result-reuse)
-- ADR-007(AI 결과는 DB에 저장하지 않음)의 예외: 인사이트 작업이 COMPLETED가 된 것을 backend가 처음 봤을 때 결과만 한 번 저장한다.
-- 같은 기업·상품·기간(정규화한 from·to)을 같은 날(Asia/Seoul, 접수 시각 기준) 다시 접수하면 AI를 부르지 않고 이 행의 jobId를 돌려준다.
-- FAILED 작업, AI에 보낸 입력(input), 개인 단위 데이터는 저장하지 않는다(ADR-018, AIR-010).
-- 이름은 camelCase·표 단수형(ADR-004), 기본 키 uuid gen_random_uuid()(ADR-005).
-- 지난 날짜 행은 지우지 않는다(보관 기간은 ADR-053 미정 사항).
-- 새 표라 기존 행·잠금 문제는 없다. 옛 인스턴스는 이 표를 읽거나 쓰지 않으므로 함께 떠 있어도 실패하지 않는다.
create table "aiInsight" (
  id                       uuid default gen_random_uuid() primary key,
  "companyId"              uuid not null,
  "productId"              uuid not null,
  "fromDate"               date not null,
  "toDate"                 date not null,
  "jobId"                  text not null unique,
  "traceId"                text,
  result                   jsonb not null,
  "requestedAt"            timestamptz not null,
  "requestedDate"          date not null,
  "completedAt"            timestamptz not null,
  check ("fromDate" <= "toDate"),
  unique ("companyId", "productId", "fromDate", "toDate", "requestedDate")
);
alter table "aiInsight" add constraint "aiInsight_companyId_fkey" foreign key ("companyId") references company (id);
alter table "aiInsight" add constraint "aiInsight_productId_fkey" foreign key ("productId") references product (id);
create index "aiInsight_productId_idx" on "aiInsight" ("productId");

comment on table "aiInsight" is 'AI 인사이트 완료 결과 [Must] — AI 비용을 줄이려고 인사이트 작업의 완료 결과만 저장한다(ADR-007 예외, ADR-053). 같은 기업·상품·기간은 같은 날(KST, 접수 시각 기준) 안에서 이 결과를 다시 쓰고, 날짜가 바뀌면 새로 만든다. 실패한 작업과 AI 입력은 저장하지 않는다.';
comment on column "aiInsight".id is '결과 ID';
comment on column "aiInsight"."companyId" is '작업을 만든 기업(토큰의 계정 ID). 작업 조회 소유 확인에 쓴다';
comment on column "aiInsight"."productId" is '대상 상품';
comment on column "aiInsight"."fromDate" is '정규화한 요청 기간 시작일(Asia/Seoul, 포함). AI에 보낸 from과 같다';
comment on column "aiInsight"."toDate" is '정규화한 요청 기간 종료일(Asia/Seoul, 포함). AI에 보낸 to와 같다';
comment on column "aiInsight"."jobId" is 'AI 서버가 만든 작업 ID. 작업 조회 GET /ai-jobs/{jobId}가 메모리에 없을 때 이 값으로 찾는다';
comment on column "aiInsight"."traceId" is '실행 추적 ID. AI가 주지 않았으면 NULL';
comment on column "aiInsight".result is 'AI가 준 완료 결과 JSON 그대로(작업 조회 응답 result)';
comment on column "aiInsight"."requestedAt" is '접수 시각(작업 조회 응답 createdAt)';
comment on column "aiInsight"."requestedDate" is 'requestedAt의 Asia/Seoul 날짜. 같은 날 재사용 기준';
comment on column "aiInsight"."completedAt" is 'backend가 완료를 처음 본(저장한) 시각';
