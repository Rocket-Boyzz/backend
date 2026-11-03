-- 수정본에 핵심 특징 "keyFeatures"를 더하고 "companyDescription"을 지우며, 상품 상세 설명 description을 필수로 바꾼다
-- (ROC-172, 공통 ADR-033 [제안], 저장소 ADR 2026-11-03-revision-key-features).
-- 기존 수정본은 다음 순서로 채운다(사용자 결정).
--   1. description이 NULL이거나 공백뿐이면 companyDescription으로 채운다. 지금까지 승인 때 쓰던 대체 규칙과 같은 값이다.
--   2. keyFeatures를 companyDescription으로 채운다.
--   3. keyFeatures·description을 NOT NULL로 바꾸고 companyDescription을 지운다.
-- 이미 저장된 "productCheck".hits 안의 field "companyDescription"은 그 시점 검사 기록이라 고치지 않는다.
-- 배포 주의: 이 마이그레이션 뒤에는 companyDescription 컬럼이 없다. 옛 인스턴스가 수정본을 저장하면 없는 컬럼으로 실패하므로,
-- 옛 인스턴스를 멈춘 뒤 새 인스턴스를 띄운다.
-- 컬럼 추가·채우기·제약 변경·컬럼 삭제 동안 "productRevision"이 잠긴다(ACCESS EXCLUSIVE, 수정본 저장·등록 건 상세·심사 상세가 기다림).
-- 진행 중인 트랜잭션 때문에 잠금을 오래 기다리지 않도록 상한을 둔다. 넘으면 이 마이그레이션이 실패하고 다시 기동해 재시도한다.
-- set local은 이 마이그레이션 트랜잭션에만 적용된다(Flyway는 PostgreSQL 마이그레이션을 트랜잭션 안에서 실행).
set local lock_timeout = '5s';

alter table "productRevision" add column "keyFeatures" text;

-- btrim은 공백(U+0020)만 지우므로 정규식으로 공백 문자 전체(탭·줄바꿈 포함)를 본다.
update "productRevision"
set description = "companyDescription"
where description is null or description ~ '^[[:space:]]*$';

update "productRevision" set "keyFeatures" = "companyDescription";

alter table "productRevision" alter column "keyFeatures" set not null;
alter table "productRevision" alter column description set not null;
alter table "productRevision" drop column "companyDescription";

comment on column "productRevision"."keyFeatures" is '핵심 특징(화면 "핵심 특징", 필수, 자유 텍스트. 예: 간편 조리 / 닭가슴살 사용 / 매콤한 맛). 앞뒤 공백을 빼고 저장한다. 진열 상품에는 옮기지 않는다. V7 전 수정본은 companyDescription으로 채웠다';
comment on column "productRevision".description is '상품 상세 설명(화면 "상품 상세 설명", 필수). 앞뒤 공백을 빼고 저장한다. 승인되면 그대로 product.description이 된다. V7 전에 비어 있던 수정본은 companyDescription으로 채웠다';
comment on table "productRevision" is '상품 페이지 수정본 [Must] — 저장할 때마다 새 행을 추가하는 불변 기록. 1차 분석 결과(카테고리·키워드)는 프론트가 가지고 있다가 이 화면에 채워 넣는다. 승인되면 price·description·keywords가 product의 같은 이름 컬럼이 된다(keyFeatures는 옮기지 않는다). 승인된 등록 건에는 수정본을 더 저장하지 않는다(진열 중 수정 없음).';
