-- 대표 이미지 생성(AI) 기록 (ROC-303, ai 저장소 ADR 2026-11-12 대표 이미지 생성, 공통 ADR-072 제안)
-- 1) "productImage"."imageType"에 generated(AI 생성 이미지)를 더한다. 기업이 상품 정보로 만든 이미지이고 companyId는 요청 기업이다.
--    적용하지 않은 generated 이미지는 24시간 뒤 정리 작업이 저장소 파일과 행을 지운다(수정본·상품이 가리키는 것은 지우지 않는다).
-- 2) 생성 기록 표 "productImageGeneration"을 만든다. 횟수(그룹당 3회)·입력 지문(입력이 바뀌어야 재시도)·하루 상한·진행 중 판단과
--    저장된 파일 연결만 두고, AI가 만든 글·검사 결과(check)는 저장하지 않는다(ADR-007).
--    그룹 횟수는 failed와 10분 지난 requested를 세지 않고, 기업 하루 상한은 모두 포함한 요청 전체를 센다.
-- 이름은 camelCase·표 단수형(ADR-004), 기본 키 uuid gen_random_uuid()(ADR-005).
-- 배포 주의: imageType 제약을 바꾸는 동안 "productImage"가 잠긴다(ACCESS EXCLUSIVE, 이미지 조회·업로드가 기다림). 행이 적어 짧게 끝나지만,
-- 진행 중인 트랜잭션 때문에 잠금을 오래 기다리지 않도록 상한을 둔다. 넘으면 이 마이그레이션이 실패하고 다시 기동해 재시도한다.
-- set local은 이 마이그레이션 트랜잭션에만 적용된다(Flyway는 PostgreSQL 마이그레이션을 트랜잭션 안에서 실행).
-- 옛 인스턴스는 새 표를 쓰지 않고 imageType도 upload로만 넣으므로 함께 떠 있어도 실패하지 않는다.
set local lock_timeout = '5s';

alter table "productImage" drop constraint "productImage_imageType_check";
alter table "productImage" add constraint "productImage_imageType_check"
  check ("imageType" in ('upload','internal','generated'));

comment on column "productImage"."imageType" is '기업 업로드(upload) / 운영 제작(internal) / AI 생성(generated). generated는 기업이 상품 정보로 만든 이미지(companyId = 요청 기업)이고, 수정본·상품이 가리키지 않으면 만든 지 24시간 뒤 정리 작업이 지운다';

create table "productImageGeneration" (
  id                       uuid default gen_random_uuid() primary key,
  "companyId"              uuid not null,
  "generationGroupId"      uuid not null,
  "inputHash"              text not null,
  "aiJobId"                text not null,
  status                   text default 'requested' not null check (status in ('requested','completed','failed')),
  "productImageId"         uuid,
  "createdAt"              timestamptz default now() not null,
  "completedAt"            timestamptz
);
alter table "productImageGeneration" add constraint "productImageGeneration_companyId_fkey"
  foreign key ("companyId") references company (id);
-- 이미지를 정리(삭제)해도 생성 기록은 횟수·입력 지문 근거로 남아야 하므로 지우지 않고 연결만 끊는다.
alter table "productImageGeneration" add constraint "productImageGeneration_productImageId_fkey"
  foreign key ("productImageId") references "productImage" (id) on delete set null;
create index "productImageGeneration_generationGroupId_createdAt_idx" on "productImageGeneration" ("generationGroupId", "createdAt");
create index "productImageGeneration_companyId_createdAt_idx" on "productImageGeneration" ("companyId", "createdAt");
-- 작업 조회가 AI 작업 ID로 기록을 찾는다.
create index "productImageGeneration_aiJobId_idx" on "productImageGeneration" ("aiJobId");
-- 이미지 정리 때 지워지는 이미지를 가리키는 기록을 찾는다(on delete set null).
create index "productImageGeneration_productImageId_idx" on "productImageGeneration" ("productImageId");

comment on table "productImageGeneration" is '대표 이미지 생성 기록 [Should] — AI로 대표 이미지를 만든 요청 한 번. 그룹당 최대 3회(failed와 10분 지난 requested는 세지 않음)·입력이 바뀌어야 재시도·진행 중 중복 방지의 근거이고, 기업 하루 상한은 failed·10분 지난 requested를 포함한 요청 전체를 센다(사용자 결정 2026-11-12). 요청 사실(횟수·입력 지문)과 저장된 파일 연결만 두고 AI가 만든 글·자동 검사 결과(check)는 저장하지 않는다(ADR-007).';
comment on column "productImageGeneration".id is '생성 기록 ID';
comment on column "productImageGeneration"."companyId" is '요청 기업(토큰의 계정 ID). 생성된 이미지의 companyId도 같다';
comment on column "productImageGeneration"."generationGroupId" is '생성 그룹. 상품 페이지 작성 한 번을 묶는 값으로 프론트가 만든 uuid다. 횟수를 세는 단위(등록 건은 첫 생성 때 아직 없다)';
comment on column "productImageGeneration"."inputHash" is '입력 지문. 상품명·핵심 특징(앞뒤 공백 제거, 안쪽 연속 공백 하나로)·카테고리·키워드(정리 후 정렬)를 정규화한 JSON의 SHA-256(hex). 마지막 완료된 시도와 같으면 다시 만들 수 없다';
comment on column "productImageGeneration"."aiJobId" is 'AI 서버가 만든 작업 ID. 작업 조회가 완료 결과를 저장할 때 이 값으로 기록을 찾는다';
comment on column "productImageGeneration".status is '요청됨(requested) / 완료(completed) / 실패(failed). failed는 그룹 횟수에 넣지 않는다(하루 상한에는 센다). requested로 10분이 지난 기록은 실패로 보고 처리할 때 failed로 바꾸며, 그 뒤 완료가 확인되면 completed로 바꾼다';
comment on column "productImageGeneration"."productImageId" is '생성된 이미지. 완료 전이거나 이미지를 정리해 지웠으면 NULL(삭제 시 NULL)';
comment on column "productImageGeneration"."createdAt" is '요청 시각(앱 시계). 하루 상한(Asia/Seoul 날짜)과 10분 판단의 기준이다';
comment on column "productImageGeneration"."completedAt" is '완료해 이미지를 저장한 시각. 완료하지 않았으면 NULL';
