-- 내일의 장 초기 스키마 (PostgreSQL 17)
-- 기준: 표·컬럼·값은 Confluence 데이터 스키마(3538955), Confluence에 없는 제약(UNIQUE·표 단위 CHECK·
--       부분 유일 인덱스·인덱스·외래 키·ON DELETE)은 tomorrow-market docs/erd-schema-test schema.sql을 따른다.
-- 2026-10-21 정합성 결정 반영: 연령대 6구간(10대~50대, 60세 이상), 행동 이벤트에 cart_add 추가.
-- 이름은 camelCase·표 단수형(ADR-004), 기본 키 uuid gen_random_uuid()·시각 timestamptz·필수값 NOT NULL(ADR-005),
-- 상태값은 text + CHECK(ADR-006). 시각은 UTC 저장·KST 표시, 금액은 원 단위 integer.

-- ===== 계정·권한 =====
-- 소비자 계정 [Must] 장보기·가상 구매 화면만 쓰는 계정. 고객군 분석에 쓰는 연령대·성별을 필수로 받고 그 밖의 개인 정보는 받지 않는다.
create table consumer (
  id                       uuid default gen_random_uuid() primary key,
  nickname                 text not null unique,
  "ageGroup"               text not null check ("ageGroup" in ('10대','20대','30대','40대','50대','60세 이상')),
  gender                   text not null check (gender in ('여','남')),
  status                   text default 'active' not null check (status in ('active','withdrawn')),
  "createdAt"              timestamptz default now() not null,
  "lastLoginAt"            timestamptz
);

-- 소비자 로그인 수단 [Must] 카카오·네이버·Google OAuth 연결. 이메일은 받지 않는다.
create table "consumerIdentity" (
  id                       uuid default gen_random_uuid() primary key,
  "consumerId"             uuid not null,
  provider                 text not null check (provider in ('kakao','naver','google')),
  "providerUid"            text not null,
  "createdAt"              timestamptz default now() not null,
  unique (provider, "providerUid")
);
create index "consumerIdentity_consumerId_idx" on "consumerIdentity" ("consumerId");

-- 기업 계정 [Must] 기업 하나 = 로그인 계정 하나. 가입 때 회사명과 사업자등록번호를 받고 로그인은 아이디·비밀번호로 한다. 기업 관리 화면(상품 관리·대시보드·AI 인사이트)과 상품 등록 도우미만 쓴다.
create table company (
  id                       uuid default gen_random_uuid() primary key,
  name                     text not null,
  "bizRegNo"               text not null unique check ("bizRegNo" ~ '^[0-9]{10}$'),
  "loginId"                text not null unique,
  "passwordHash"           text not null,
  status                   text default 'active' not null check (status in ('active','suspended')),
  "createdAt"              timestamptz default now() not null,
  "lastLoginAt"            timestamptz
);

-- 운영자 계정 [Must] 서비스 운영자. 진열 요청 심사와 기존 상품 적재를 한다.
create table operator (
  id                       uuid default gen_random_uuid() primary key,
  "loginId"                text not null unique,
  "passwordHash"           text not null,
  "createdAt"              timestamptz default now() not null,
  "lastLoginAt"            timestamptz
);

-- ===== 카탈로그·가격 =====
-- 카테고리 [Must] 대분류(식품) → 카테고리(5개) → 세부 카테고리 3단 트리. 가격 통계와 상품 간 비교는 세부 카테고리 기준이다.
create table category (
  id                       integer generated always as identity primary key,
  "parentCategoryId"       integer,
  depth                    smallint not null check (depth between 1 and 3),
  name                     text not null,
  "naverCategoryCode"      text,
  "isOpen"                 boolean default true not null,
  "sortOrder"              smallint default 0 not null,
  unique ("parentCategoryId", name),
  check ((depth = 1) = ("parentCategoryId" is null))
);

-- 진열 상품 [Must] 소비자 목록에 나오는 상품. 기존 상품은 운영자가 바로 적재하고(기업과 연결하지 않음), 테스트 상품은 운영자 승인 때 행이 생긴다. 기업은 자기 상품을 언제든 내릴 수 있다(status = hidden). 진열된 상품의 내용은 수정하지 않는다.
create table product (
  id                       uuid default gen_random_uuid() primary key,
  "productType"            text not null check ("productType" in ('existing','upcoming')),
  "categoryId"             integer not null,
  "companyId"              uuid,
  name                     text not null,
  price                    integer not null check (price > 0),
  "unitLabel"              text not null,
  description              text not null,
  keywords                 text[] default '{}' not null check (cardinality(keywords) <= 10),
  "mainProductImageId"     uuid not null,
  "publishedProductRevisionId" uuid,
  status                   text default 'listed' not null check (status in ('listed','hidden')),
  "listedAt"               timestamptz default now() not null,
  "createdAt"              timestamptz default now() not null,
  "updatedAt"              timestamptz default now() not null,
  check (("productType" = 'upcoming') = ("companyId" is not null)),
  check ("productType" = 'existing' or "publishedProductRevisionId" is not null)
);
create index "product_categoryId_status_idx" on product ("categoryId", status);
create index "product_companyId_idx" on product ("companyId");
create index product_keywords_idx on product using gin (keywords);

-- 세부 카테고리 가격 통계 [Must] 서버가 계산한 낱개 가격 기준 평균가·참고 범위 스냅샷. 1차 분석 화면에서 카테고리로 찾아 보여 준다. 표본 상품 목록을 함께 저장해 같은 표본으로 재계산·대조한다.
create table "categoryPriceStat" (
  id                       uuid default gen_random_uuid() primary key,
  "categoryId"             integer not null,
  "sampleCount"            integer not null check ("sampleCount" >= 0),
  "avgPrice"               integer,
  "refLowPrice"            integer,
  "refHighPrice"           integer,
  "sampleProductIds"       uuid[] not null,
  "methodVersion"          text not null,
  status                   text not null check (status in ('ok','insufficient')),
  "computedAt"             timestamptz default now() not null,
  check ((status = 'ok') = ("avgPrice" is not null))
);
create index "categoryPriceStat_categoryId_computedAt_idx" on "categoryPriceStat" ("categoryId", "computedAt");

-- 상품 이미지 [Must] 상품 이미지 파일. 파일은 오브젝트 저장소에 두고 DB에는 경로와 메타데이터만 둔다. 기업은 정해진 크기(px)로 올리므로 가로·세로는 저장하지 않는다.
create table "productImage" (
  id                       uuid default gen_random_uuid() primary key,
  "companyId"              uuid,
  "imageType"              text not null check ("imageType" in ('upload','internal')),
  "storageKey"             text not null unique,
  "mimeType"               text not null check ("mimeType" in ('image/jpeg','image/png','image/webp')),
  "byteSize"               integer not null check ("byteSize" > 0),
  "createdAt"              timestamptz default now() not null
);

-- ===== 상품 등록 도우미 =====
-- 상품 등록 건 [Must] 상품 페이지 작성부터 승인까지의 등록 건. 화면의 진열 요청 상태(요청 전·승인 대기·승인·반려)를 그대로 쓴다. 1차 분석 결과는 저장하지 않으므로 어떤 경로로 들어왔는지만 남긴다.
create table "productDraft" (
  id                       uuid default gen_random_uuid() primary key,
  "companyId"              uuid not null,
  "entryPath"              text not null check ("entryPath" in ('analysis','direct')),
  status                   text default 'draft' not null check (status in ('draft','pending','approved','rejected')),
  "latestProductRevisionId" uuid,
  "productId"              uuid unique,
  "createdAt"              timestamptz default now() not null,
  "updatedAt"              timestamptz default now() not null,
  check (status <> 'approved' or "productId" is not null)
);
create index "productDraft_companyId_status_idx" on "productDraft" ("companyId", status);

-- 상품 페이지 수정본 [Must] 저장할 때마다 새 행을 추가하는 불변 기록. 1차 분석 결과(카테고리·키워드)는 프론트가 가지고 있다가 이 화면에 채워 넣는다. 승인되면 price·description·keywords가 product의 같은 이름 컬럼이 된다. 승인된 등록 건에는 수정본을 더 저장하지 않는다(진열 중 수정 없음).
create table "productRevision" (
  id                       uuid default gen_random_uuid() primary key,
  "productDraftId"         uuid not null,
  "revisionNo"             integer not null check ("revisionNo" >= 1),
  name                     text not null,
  "categoryId"             integer not null,
  price                    integer not null check (price >= 100),
  "unitLabel"              text not null,
  "companyDescription"     text not null,
  keywords                 text[] default '{}' not null check (cardinality(keywords) <= 10),
  description              text,
  "mainProductImageId"     uuid not null,
  "createdAt"              timestamptz default now() not null,
  unique ("productDraftId", "revisionNo")
);

-- 문구 검사 결과 [Must] 기업 수정본 하나에 대한 문구 검사 결과. 실제 브랜드·상품을 특정할 수 있는 이름 등을 찾는다(규칙 세부는 확인 중). 제출은 최신 수정본의 최신 검사가 pass일 때만 허용한다.
create table "productCheck" (
  id                       uuid default gen_random_uuid() primary key,
  "productRevisionId"      uuid not null,
  result                   text not null check (result in ('pass','fail')),
  hits                     jsonb default '[]' not null,
  "checkedAt"              timestamptz default now() not null
);
create index "productCheck_productRevisionId_checkedAt_idx" on "productCheck" ("productRevisionId", "checkedAt");

-- 운영자 심사 [Must] 진열 요청 1건과 그 결과. 반려 사유는 기업 관리 화면에 그대로 보인다. 승인 대기는 등록 건마다 하나만 허용한다.
create table "productReview" (
  id                       uuid default gen_random_uuid() primary key,
  "productDraftId"         uuid not null,
  "productRevisionId"      uuid not null,
  "submittedAt"            timestamptz default now() not null,
  status                   text default 'pending' not null check (status in ('pending','approved','rejected')),
  reason                   text,
  "operatorId"             uuid,
  "reviewedAt"             timestamptz,
  check (status <> 'rejected' or reason is not null),
  check ((status = 'pending') = ("reviewedAt" is null))
);
create unique index "productReviewOnePending" on "productReview" ("productDraftId") where status = 'pending';
create index "productReview_status_submittedAt_idx" on "productReview" (status, "submittedAt");

-- ===== 가상 주문 =====
-- 가상 주문 [Must] 실결제·배송 없이 완료한 주문. 결제 수단·승인 번호는 화면 연출용 가상 값이다.
create table "virtualOrder" (
  id                       uuid default gen_random_uuid() primary key,
  "orderNo"                text not null unique,
  "consumerId"             uuid not null,
  "purchasePath"           text not null check ("purchasePath" in ('cart','direct')),
  "totalAmount"            integer not null check ("totalAmount" >= 0),
  "payLabel"               text,
  "createdAt"              timestamptz default now() not null
);
create index "virtualOrder_consumerId_createdAt_idx" on "virtualOrder" ("consumerId", "createdAt");

-- 가상 주문 상품 [Must] 주문 당시 상품명·제시 가격을 스냅샷으로 둔다. 현재 구현의 orders.items(JSONB)를 행으로 나눈 것.
create table "virtualOrderItem" (
  "virtualOrderId"         uuid not null,
  "productId"              uuid not null,
  quantity                 integer not null check (quantity between 1 and 99),
  "presentedPrice"         integer not null check ("presentedPrice" > 0),
  "productName"            text not null,
  primary key ("virtualOrderId", "productId")
);

-- ===== 행동 이벤트 =====
-- 행동 이벤트 [Must] 대시보드 지표의 유일한 원천. 추가만 하고 고치지 않는다. 목록에 보인 상품은 상품마다 impression 한 행으로 남기고(목록 묶음 표는 두지 않음), 상세를 열면 product_view, 장바구니에 담으면 cart_add(지표에는 쓰지 않음), 가상 결제하면 virtual_purchase. id는 브라우저가 만들고 같은 ID는 한 번만 저장한다.
create table "behaviorEvent" (
  id                       uuid primary key,
  "eventType"              text not null check ("eventType" in ('impression','product_view','cart_add','virtual_purchase')),
  "consumerId"             uuid not null,
  "productId"              uuid not null,
  "categoryId"             integer not null,
  "ageGroup"               text not null check ("ageGroup" in ('10대','20대','30대','40대','50대','60세 이상')),
  gender                   text not null check (gender in ('여','남')),
  "presentedPrice"         integer not null check ("presentedPrice" > 0),
  quantity                 integer check (quantity between 1 and 99),
  "virtualOrderId"         uuid,
  "occurredAt"             timestamptz not null,
  "receivedAt"             timestamptz default now() not null,
  check (("eventType" = 'virtual_purchase') = (quantity is not null)),
  check (("eventType" = 'virtual_purchase') = ("virtualOrderId" is not null))
);
create index "behaviorEvent_productId_eventType_occurredAt_idx" on "behaviorEvent" ("productId", "eventType", "occurredAt");
create index "behaviorEvent_categoryId_eventType_occurredAt_idx" on "behaviorEvent" ("categoryId", "eventType", "occurredAt");
create index "behaviorEvent_consumerId_occurredAt_idx" on "behaviorEvent" ("consumerId", "occurredAt");

-- ===== 외래 키 =====
alter table "consumerIdentity" add constraint "consumerIdentity_consumerId_fkey" foreign key ("consumerId") references consumer (id) on delete cascade;
alter table category add constraint "category_parentCategoryId_fkey" foreign key ("parentCategoryId") references category (id);
alter table product add constraint "product_categoryId_fkey" foreign key ("categoryId") references category (id);
alter table product add constraint "product_companyId_fkey" foreign key ("companyId") references company (id);
alter table product add constraint "product_mainProductImageId_fkey" foreign key ("mainProductImageId") references "productImage" (id);
alter table product add constraint "product_publishedProductRevisionId_fkey" foreign key ("publishedProductRevisionId") references "productRevision" (id);
alter table "categoryPriceStat" add constraint "categoryPriceStat_categoryId_fkey" foreign key ("categoryId") references category (id);
alter table "productImage" add constraint "productImage_companyId_fkey" foreign key ("companyId") references company (id);
alter table "productDraft" add constraint "productDraft_companyId_fkey" foreign key ("companyId") references company (id);
alter table "productDraft" add constraint "productDraft_latestProductRevisionId_fkey" foreign key ("latestProductRevisionId") references "productRevision" (id);
alter table "productDraft" add constraint "productDraft_productId_fkey" foreign key ("productId") references product (id);
alter table "productRevision" add constraint "productRevision_productDraftId_fkey" foreign key ("productDraftId") references "productDraft" (id) on delete cascade;
alter table "productRevision" add constraint "productRevision_categoryId_fkey" foreign key ("categoryId") references category (id);
alter table "productRevision" add constraint "productRevision_mainProductImageId_fkey" foreign key ("mainProductImageId") references "productImage" (id);
alter table "productCheck" add constraint "productCheck_productRevisionId_fkey" foreign key ("productRevisionId") references "productRevision" (id) on delete cascade;
alter table "productReview" add constraint "productReview_productDraftId_fkey" foreign key ("productDraftId") references "productDraft" (id) on delete cascade;
alter table "productReview" add constraint "productReview_productRevisionId_fkey" foreign key ("productRevisionId") references "productRevision" (id);
alter table "productReview" add constraint "productReview_operatorId_fkey" foreign key ("operatorId") references operator (id);
alter table "virtualOrder" add constraint "virtualOrder_consumerId_fkey" foreign key ("consumerId") references consumer (id);
alter table "virtualOrderItem" add constraint "virtualOrderItem_virtualOrderId_fkey" foreign key ("virtualOrderId") references "virtualOrder" (id) on delete cascade;
alter table "virtualOrderItem" add constraint "virtualOrderItem_productId_fkey" foreign key ("productId") references product (id);
alter table "behaviorEvent" add constraint "behaviorEvent_consumerId_fkey" foreign key ("consumerId") references consumer (id);
alter table "behaviorEvent" add constraint "behaviorEvent_productId_fkey" foreign key ("productId") references product (id);
alter table "behaviorEvent" add constraint "behaviorEvent_categoryId_fkey" foreign key ("categoryId") references category (id);
alter table "behaviorEvent" add constraint "behaviorEvent_virtualOrderId_fkey" foreign key ("virtualOrderId") references "virtualOrder" (id);

-- 외래 키 조회용 인덱스(앞에서 만든 인덱스의 첫 컬럼과 겹치지 않는 것만)
create index "product_mainProductImageId_idx" on product ("mainProductImageId");
create index "product_publishedProductRevisionId_idx" on product ("publishedProductRevisionId");
create index "productImage_companyId_idx" on "productImage" ("companyId");
create index "productDraft_latestProductRevisionId_idx" on "productDraft" ("latestProductRevisionId");
create index "productRevision_categoryId_idx" on "productRevision" ("categoryId");
create index "productRevision_mainProductImageId_idx" on "productRevision" ("mainProductImageId");
create index "productReview_productRevisionId_idx" on "productReview" ("productRevisionId");
create index "productReview_operatorId_idx" on "productReview" ("operatorId");
create index "virtualOrderItem_productId_idx" on "virtualOrderItem" ("productId");
create index "behaviorEvent_virtualOrderId_idx" on "behaviorEvent" ("virtualOrderId");

-- ===== 표·컬럼 설명 =====
comment on table consumer is '소비자 계정 [Must] — 장보기·가상 구매 화면만 쓰는 계정. 고객군 분석에 쓰는 연령대·성별을 필수로 받고 그 밖의 개인 정보는 받지 않는다.';
comment on column consumer.id is '소비자 ID';
comment on column consumer.nickname is '화면 표시 이름';
comment on column consumer."ageGroup" is '연령대';
comment on column consumer.gender is '성별';
comment on column consumer.status is '탈퇴해도 행은 지우지 않는다(이벤트 보존)';
comment on column consumer."createdAt" is '가입 시각';
comment on column consumer."lastLoginAt" is '마지막 로그인. 가입 후 아직 로그인 전이면 NULL';
comment on table "consumerIdentity" is '소비자 로그인 수단 [Must] — 카카오·네이버·Google OAuth 연결. 이메일은 받지 않는다.';
comment on column "consumerIdentity".id is '로그인 수단 ID';
comment on column "consumerIdentity"."consumerId" is '소비자';
comment on column "consumerIdentity".provider is 'OAuth 제공자';
comment on column "consumerIdentity"."providerUid" is '제공자가 준 고유 ID';
comment on column "consumerIdentity"."createdAt" is '연결 시각';
comment on table company is '기업 계정 [Must] — 기업 하나 = 로그인 계정 하나. 가입 때 회사명과 사업자등록번호를 받고 로그인은 아이디·비밀번호로 한다. 기업 관리 화면(상품 관리·대시보드·AI 인사이트)과 상품 등록 도우미만 쓴다.';
comment on column company.id is '기업 ID';
comment on column company.name is '회사명. 운영자 화면에서 거래 기업 확인용, 소비자에게는 노출하지 않음';
comment on column company."bizRegNo" is '사업자등록번호 10자리(가입 때 1회 입력). 운영자가 거래 기업 확인에 쓰고 로그인에는 쓰지 않는다';
comment on column company."loginId" is '로그인 아이디';
comment on column company."passwordHash" is '비밀번호 해시(scrypt)';
comment on column company.status is '사용 / 정지';
comment on column company."createdAt" is '가입 시각';
comment on column company."lastLoginAt" is '마지막 로그인. 가입 후 아직 로그인 전이면 NULL';
comment on table operator is '운영자 계정 [Must] — 서비스 운영자. 진열 요청 심사와 기존 상품 적재를 한다.';
comment on column operator.id is '운영자 ID';
comment on column operator."loginId" is '로그인 아이디';
comment on column operator."passwordHash" is 'scrypt 해시';
comment on column operator."createdAt" is '등록 시각';
comment on column operator."lastLoginAt" is '마지막 로그인. 계정 생성 후 아직 로그인 전이면 NULL';
comment on table category is '카테고리 [Must] — 대분류(식품) → 카테고리(5개) → 세부 카테고리 3단 트리. 가격 통계와 상품 간 비교는 세부 카테고리 기준이다.';
comment on column category.id is '카테고리 ID';
comment on column category."parentCategoryId" is '상위 카테고리. 대분류는 NULL';
comment on column category.depth is '1 대분류 · 2 중분류 · 3 소분류(세부 카테고리)';
comment on column category.name is '이름';
comment on column category."naverCategoryCode" is '네이버 쇼핑인사이트 분야 코드. 1차 분석 때 트렌드 API를 부를 때 쓴다. NULL이면 외부 분석 불가로 표시';
comment on column category."isOpen" is 'false면 메뉴에 "준비 중"';
comment on column category."sortOrder" is '표시 순서';
comment on table product is '진열 상품 [Must] — 소비자 목록에 나오는 상품. 기존 상품은 운영자가 바로 적재하고(기업과 연결하지 않음), 테스트 상품은 운영자 승인 때 행이 생긴다. 기업은 자기 상품을 언제든 내릴 수 있다(status = hidden). 진열된 상품의 내용은 수정하지 않는다.';
comment on column product.id is '상품 ID';
comment on column product."productType" is '기존 상품 / 테스트 상품';
comment on column product."categoryId" is '세부 카테고리';
comment on column product."companyId" is '테스트 상품만. 소유 기업(기존 상품은 서비스에 가입하지 않은 기업 것이라 NULL)';
comment on column product.name is '상품명';
comment on column product.price is '정가(원). 테스트 상품은 기업이 확정한 테스트 가격';
comment on column product."unitLabel" is '용량/구성 표기. 예: 120g';
comment on column product.description is '소개문(운영 제작 또는 승인된 수정본)';
comment on column product.keywords is '검색·분류용 키워드 목록. 테스트 상품은 승인 때 productRevision.keywords를 옮기고, 기존 상품은 운영자가 넣는다';
comment on column product."mainProductImageId" is '대표 이미지';
comment on column product."publishedProductRevisionId" is '진열에 쓰인(승인된) 수정본. 테스트 상품만, 기존 상품은 NULL';
comment on column product.status is '진열 / 내림. 기업은 자기 상품을 승인 없이 내릴 수 있다';
comment on column product."listedAt" is '처음 진열된 시각 = 반응 수집 시작일';
comment on column product."createdAt" is '생성 시각';
comment on column product."updatedAt" is '수정 시각';
comment on table "categoryPriceStat" is '세부 카테고리 가격 통계 [Must] — 서버가 계산한 낱개 가격 기준 평균가·참고 범위 스냅샷. 1차 분석 화면에서 카테고리로 찾아 보여 준다. 표본 상품 목록을 함께 저장해 같은 표본으로 재계산·대조한다.';
comment on column "categoryPriceStat".id is '통계 ID';
comment on column "categoryPriceStat"."categoryId" is '세부 카테고리';
comment on column "categoryPriceStat"."sampleCount" is '산출 상품 수';
comment on column "categoryPriceStat"."avgPrice" is '평균가. 표본 부족(insufficient)이면 NULL';
comment on column "categoryPriceStat"."refLowPrice" is '참고 범위 하한. 표본 부족이면 NULL';
comment on column "categoryPriceStat"."refHighPrice" is '참고 범위 상한. 표본 부족이면 NULL';
comment on column "categoryPriceStat"."sampleProductIds" is '계산에 쓴 상품 ID 목록';
comment on column "categoryPriceStat"."methodVersion" is '산식 버전(범위 산식 확정 전 잠정)';
comment on column "categoryPriceStat".status is '정상 / 표본 부족';
comment on column "categoryPriceStat"."computedAt" is '갱신 시점(화면 표시)';
comment on table "productImage" is '상품 이미지 [Must] — 상품 이미지 파일. 파일은 오브젝트 저장소에 두고 DB에는 경로와 메타데이터만 둔다. 기업은 정해진 크기(px)로 올리므로 가로·세로는 저장하지 않는다.';
comment on column "productImage".id is '파일 ID';
comment on column "productImage"."companyId" is '올린 기업. 운영자 제작 이미지는 NULL';
comment on column "productImage"."imageType" is '기업 업로드 / 운영 제작. AI 생성 이미지는 Should 구현 시 추가';
comment on column "productImage"."storageKey" is '오브젝트 저장소 경로';
comment on column "productImage"."mimeType" is '허용 형식(JPG·PNG·WebP, 정책 확정 전 잠정)';
comment on column "productImage"."byteSize" is '크기. 최대값은 설정으로 검사';
comment on column "productImage"."createdAt" is '저장 시각';
comment on table "productDraft" is '상품 등록 건 [Must] — 상품 페이지 작성부터 승인까지의 등록 건. 화면의 진열 요청 상태(요청 전·승인 대기·승인·반려)를 그대로 쓴다. 1차 분석 결과는 저장하지 않으므로 어떤 경로로 들어왔는지만 남긴다.';
comment on column "productDraft".id is '등록 건 ID';
comment on column "productDraft"."companyId" is '기업';
comment on column "productDraft"."entryPath" is '아이디어 분석을 거쳐 왔는지 / 바로 만들기인지 (화면 진입 경로)';
comment on column "productDraft".status is '요청 전 / 승인 대기 / 승인 / 반려';
comment on column "productDraft"."latestProductRevisionId" is '최신 수정본. 등록 건을 만든 직후 첫 수정본 저장 전에만 NULL';
comment on column "productDraft"."productId" is '승인 때 만든 진열 상품. 첫 승인 전이면 NULL';
comment on column "productDraft"."createdAt" is '생성 시각';
comment on column "productDraft"."updatedAt" is '상태 변경 시각';
comment on table "productRevision" is '상품 페이지 수정본 [Must] — 저장할 때마다 새 행을 추가하는 불변 기록. 1차 분석 결과(카테고리·키워드)는 프론트가 가지고 있다가 이 화면에 채워 넣는다. 승인되면 price·description·keywords가 product의 같은 이름 컬럼이 된다. 승인된 등록 건에는 수정본을 더 저장하지 않는다(진열 중 수정 없음).';
comment on column "productRevision".id is '수정본 ID';
comment on column "productRevision"."productDraftId" is '등록 건';
comment on column "productRevision"."revisionNo" is '수정 순번';
comment on column "productRevision".name is '상품명';
comment on column "productRevision"."categoryId" is '세부 카테고리. 1차 분석 결과를 채워 넣거나 직접 선택';
comment on column "productRevision".price is '기업이 확정한 테스트 가격(원). 승인되면 product.price가 된다';
comment on column "productRevision"."unitLabel" is '용량/구성 표기. 예: 120g';
comment on column "productRevision"."companyDescription" is '기업이 직접 쓴 상품 설명. description이 비어 있으면 승인 때 이 값을 product.description에 넣는다';
comment on column "productRevision".keywords is '상품 키워드. 1차 분석 결과를 채워 넣고 기업이 고칠 수 있다. 승인되면 product.keywords로 옮긴다';
comment on column "productRevision".description is '소비자용 소개문(AI 초안을 기업이 고친 최종본). 승인되면 product.description이 된다. 비어 있으면 companyDescription을 쓴다';
comment on column "productRevision"."mainProductImageId" is '대표 이미지';
comment on column "productRevision"."createdAt" is '저장 시각';
comment on table "productCheck" is '문구 검사 결과 [Must] — 기업 수정본 하나에 대한 문구 검사 결과. 실제 브랜드·상품을 특정할 수 있는 이름 등을 찾는다(규칙 세부는 확인 중). 제출은 최신 수정본의 최신 검사가 pass일 때만 허용한다.';
comment on column "productCheck".id is '검사 ID';
comment on column "productCheck"."productRevisionId" is '검사한 수정본';
comment on column "productCheck".result is '통과 / 미통과';
comment on column "productCheck".hits is '걸린 표현과 위치';
comment on column "productCheck"."checkedAt" is '검사 시각';
comment on table "productReview" is '운영자 심사 [Must] — 진열 요청 1건과 그 결과. 반려 사유는 기업 관리 화면에 그대로 보인다. 승인 대기는 등록 건마다 하나만 허용한다.';
comment on column "productReview".id is '심사 ID';
comment on column "productReview"."productDraftId" is '등록 건';
comment on column "productReview"."productRevisionId" is '제출한 수정본';
comment on column "productReview"."submittedAt" is '진열 요청 시각';
comment on column "productReview".status is '대기 / 승인 / 반려 (productDraft.status와 같은 값)';
comment on column "productReview".reason is '반려 사유(반려일 때만 필요). CHECK로 강제, 대기·승인이면 비움';
comment on column "productReview"."operatorId" is '심사한 운영자. 심사 대기 중이면 NULL';
comment on column "productReview"."reviewedAt" is '심사 시각. 심사 대기 중이면 NULL';
comment on table "virtualOrder" is '가상 주문 [Must] — 실결제·배송 없이 완료한 주문. 결제 수단·승인 번호는 화면 연출용 가상 값이다.';
comment on column "virtualOrder".id is '주문 ID';
comment on column "virtualOrder"."orderNo" is '화면 표시 주문번호';
comment on column "virtualOrder"."consumerId" is '주문한 소비자';
comment on column "virtualOrder"."purchasePath" is '장바구니 결제 / 바로 구매';
comment on column "virtualOrder"."totalAmount" is '합계(원)';
comment on column "virtualOrder"."payLabel" is '화면에 보여 준 가상 결제 수단 이름. 수단을 고르지 않고 결제하면 NULL';
comment on column "virtualOrder"."createdAt" is '주문 완료 시각';
comment on table "virtualOrderItem" is '가상 주문 상품 [Must] — 주문 당시 상품명·제시 가격을 스냅샷으로 둔다. 현재 구현의 orders.items(JSONB)를 행으로 나눈 것.';
comment on column "virtualOrderItem"."virtualOrderId" is '주문';
comment on column "virtualOrderItem"."productId" is '상품';
comment on column "virtualOrderItem".quantity is '수량';
comment on column "virtualOrderItem"."presentedPrice" is '주문 때 보여 준 가격(behaviorEvent.presentedPrice와 같은 뜻)';
comment on column "virtualOrderItem"."productName" is '주문 당시 상품명';
comment on table "behaviorEvent" is '행동 이벤트 [Must] — 대시보드 지표의 유일한 원천. 추가만 하고 고치지 않는다. 목록에 보인 상품은 상품마다 impression 한 행으로 남기고(목록 묶음 표는 두지 않음), 상세를 열면 product_view, 장바구니에 담으면 cart_add(지표에는 쓰지 않음), 가상 결제하면 virtual_purchase. id는 브라우저가 만들고 같은 ID는 한 번만 저장한다.';
comment on column "behaviorEvent".id is '이벤트 고유 ID. 클라이언트가 만들고, 같은 ID로 다시 보내면 무시한다';
comment on column "behaviorEvent"."eventType" is '노출 / 상세 조회 / 장바구니 담기 / 가상 구매. 장바구니 담기는 기록만 하고 지표에는 쓰지 않는다';
comment on column "behaviorEvent"."consumerId" is '행동한 소비자(로그인 필수). 기업·운영자 행동은 기록하지 않는다';
comment on column "behaviorEvent"."productId" is '상품';
comment on column "behaviorEvent"."categoryId" is '발생 시점 세부 카테고리(비교 집계용)';
comment on column "behaviorEvent"."ageGroup" is '서버가 프로필에서 채운 연령대';
comment on column "behaviorEvent".gender is '서버가 프로필에서 채운 성별';
comment on column "behaviorEvent"."presentedPrice" is '화면에 보여 준 가격';
comment on column "behaviorEvent".quantity is '가상 구매 수량(구매일 때만)';
comment on column "behaviorEvent"."virtualOrderId" is '가상 구매의 주문(구매일 때만)';
comment on column "behaviorEvent"."occurredAt" is '발생 시각(브라우저)';
comment on column "behaviorEvent"."receivedAt" is '서버 수신 시각';
