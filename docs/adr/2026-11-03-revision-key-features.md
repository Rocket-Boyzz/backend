# 수정본 핵심 특징(keyFeatures) 추가, companyDescription 제거, 상품 상세 설명(description) 필수

- 상태: 확정 (저장소 결정. 공통 ADR-033은 아직 제안이고, ADR-033이 정하지 않은 keyFeatures 형식(문자열 하나)과 기존 데이터 처리는 이 ADR에서 정했다). 일부 대체됨(→ 2026-11-03-product-total-amount.md: 결정 2 필수값 순서에 totalAmount 추가, 결정 5 latestRevision·revision 필드 11개 → 13개, 결정 6 진열 요청 재확인에 totalAmount 추가)
- 날짜: 2026-11-03
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-172(frontend ROC-43), 공통 ADR-033 [제안](Confluence「ADR 2026-11-02」 https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/8617985), Confluence 백엔드 API 명세서 §6 · 데이터 스키마 productRevision, `2026-10-29-product-draft-api.md`, `2026-10-29-content-check.md`, `2026-10-29-product-review-submit-approve.md`, `2026-10-29-confluence-spec-gaps.md`

## 배경
공통 ADR-033은 상품 페이지 수정본의 입력란을 바꿨다.
- `productRevision`에 핵심 특징 `keyFeatures`(text, NOT NULL)를 더한다. 화면 이름 "핵심 특징", 필수, 자유 텍스트(예: "간편 조리 / 닭가슴살 사용 / 매콤한 맛").
- `companyDescription` 컬럼과 API 필드를 없앤다.
- 설명은 `description` 하나다. 화면 이름 "상품 상세 설명", 필수(NOT NULL). "비우면 승인 때 companyDescription을 소개문으로 쓴다"는 규칙은 없앤다.
- 필수값·공백 처리·길이 상한·금지어 검사 순서도 정했다(아래 결정 1~4).

ADR-033은 keyFeatures의 형식과 기존 데이터 처리를 정하지 않았다. 프론트 ROC-43이 이미 문자열 하나로 구현했고(`revision.keyFeatures.trim()`), 기존 수정본 처리는 사용자가 정했다.

## 결정

### API
1. `POST /product-drafts/{productDraftId}/revisions` 요청은 `{ name, categoryId, price, unitLabel, keyFeatures, keywords: [], description, mainProductImageId }`이다. `keyFeatures`는 문자열 하나(text)다.
   - 요청에 `companyDescription`을 보내도 다른 알 수 없는 필드처럼 무시한다(Spring Boot 기본 매퍼는 알 수 없는 필드에 실패하지 않는다. 전역 설정은 바꾸지 않았다). 오류로 거부하지 않는다.
2. 400 `REQUIRED_FIELD_MISSING` 대상과 `details.fields` 순서: `name`·`categoryId`·`price`·`unitLabel`·`keyFeatures`·`description`·`mainProductImageId`. 빠진 것을 모두 담는다. 본문이 없으면 일곱 항목 모두.
   - `keyFeatures`·`description`은 키 없음·null·빈 문자열·공백뿐(`String.isBlank`, 전각 공백 포함)이면 누락이다.
   - 안내 문구: `keyFeatures` "핵심 특징을 입력해 주세요.", `description` "상품 상세 설명을 입력해 주세요."
3. `keyFeatures`·`description`은 앞뒤 공백을 빼고(`String.strip`) 저장한다. 길이 상한은 두지 않는다. 안쪽 줄바꿈·공백은 그대로 둔다.
4. 문구 검사 대상과 hit 정렬 순서: `name` → `keyFeatures` → `description` → `keywords[i]` → `unitLabel`. hit의 `field`는 `keyFeatures`다.
5. `GET /product-drafts/{productDraftId}`의 `latestRevision`과 운영자 심사 상세 `revision`은 `companyDescription` 대신 `keyFeatures`를 준다(필드 11개 그대로). `companyDescription` 키는 없다. 수정본 저장 응답(201 `{ id, revisionNo, productCheck, createdAt }`)은 수정본 내용을 담지 않으므로 바뀌지 않는다.
6. 진열 요청(`submit`)의 필수 정보 재확인(400 `REQUIRED_FIELD_MISSING`)은 `name`·`unitLabel`·`keyFeatures`·`description`·대표 이미지다. `companyDescription` 확인은 없앴다.
7. 승인 때 `product.description` = 심사 대상 수정본 `description` 그대로다(대체 규칙 없음). `keyFeatures`는 진열 상품(`product`)에 옮기지 않는다. 소비자 상세 노출은 정하지 않았다(확인 필요).

### 스키마 (V7 `V7__product_revision_key_features.sql`)
- 맨 앞에 `set local lock_timeout = '5s'`(V5·V6과 같음). 컬럼 추가·채우기·제약 변경·컬럼 삭제 동안 `productRevision`이 잠긴다.
- 기존 수정본은 다음 순서로 처리한다(사용자 결정).
  1. `description`이 NULL이거나 공백뿐이면 `companyDescription`으로 채운다. 지금까지 승인 때 쓰던 대체 규칙과 같은 값이 되어, 이미 진열된 상품의 `product.description`과 수정본의 설명이 맞는다.
  2. `keyFeatures`를 `companyDescription`으로 채운다. 기업이 직접 쓴 설명이 핵심 특징에 가장 가까운 값이다.
  3. `keyFeatures`·`description`을 NOT NULL로 바꾸고 `companyDescription` 컬럼을 지운다.
- V7은 옮긴 값의 앞뒤 공백을 정리하지 않는다. 공백 제거는 저장 API가 새로 저장할 때만 한다(결정 3). V7 전 행은 기업이 다시 저장하면 정리된다.
- 컬럼 수는 그대로다(추가 1, 삭제 1). `SchemaMigrationTests`의 131개 그대로.
- 이미 저장된 `productCheck.hits` 안의 `"field": "companyDescription"`은 고치지 않고 이력으로 둔다. 검사 행은 그 시점 수정본에 대한 기록이고, 그 수정본의 `keyFeatures`는 V7에서 같은 값으로 채워진다. 프론트는 오래된 검사 결과에 `companyDescription` 필드가 나올 수 있다(진열 요청은 최신 수정본의 최신 검사만 보므로, 새로 저장하면 사라진다).
- 번호: `git fetch` 뒤 origin/develop(9ab9f9b)과 모든 원격 브랜치, 열린 PR(없음)에 V7 이상이 없음을 확인하고 V7을 썼다.

## 고려한 대안
- `keyFeatures`를 문자열 배열(text[])로: 프론트 ROC-43이 이미 문자열 하나로 구현했고, ADR-033 예시도 "/"로 구분한 자유 텍스트다.
- 요청의 `companyDescription`을 400 `INVALID_INPUT`으로 거부: 옛 화면이 보내도 저장이 막히지 않게 하고, 다른 알 수 없는 필드와 같은 규칙을 유지했다. 대신 옛 화면은 `keyFeatures`·`description`이 없어 400 `REQUIRED_FIELD_MISSING`을 받는다.
- 기존 수정본의 `keyFeatures`를 빈 문자열이나 고정 문구로 채움: NOT NULL은 통과하지만 진열 요청 재확인에서 누락(빈 값)이 되거나 의미 없는 값이 남는다.
- `companyDescription` 컬럼을 남겨 두고 쓰지 않음: ADR-033이 컬럼을 없애기로 했고, NOT NULL이라 남기면 새 코드가 계속 값을 넣어야 한다.
- 기존 `productCheck.hits`의 field 이름을 `keyFeatures`로 고침: 검사 기록을 사후에 고치게 되고, jsonb 갱신으로 `productCheck` 전체를 다시 써야 한다. 이력으로 두었다.
- 승인 때 `keyFeatures`를 `product`에 옮김: 소비자 화면에 보일지 정하지 않아 이번에는 옮기지 않았다.

## 영향
- 바뀌는 것: V7 마이그레이션, `ProductRevision`·`RevisionContent`, `ProductDraftService`(필수값·저장 값 정리), `ProductCheckService`(검사 순서), `ProductReviewService`(승인 설명·진열 요청 재확인), `RevisionResponse`, 테스트(수정본을 만드는 테스트 준비 코드와 BDD 연결 코드가 `keyFeatures`·`description`을 넣음, `ProductRevisionKeyFeaturesMigrationTests`), README, `docs/db-schema.html`.
- **배포 주의**: V7 적용 뒤 `companyDescription`으로 INSERT하는 옛 인스턴스는 수정본 저장이 실패한다(없는 컬럼, 500). 옛 인스턴스를 멈춘 뒤 새 인스턴스를 띄운다(롤링 배포로 두 버전이 함께 돌지 않게 한다). 되돌리려면 컬럼을 다시 만들어야 하므로 V7 전 백업을 둔다.
- frontend: 요청에 `keyFeatures`·`description`(필수)을 보내고, `latestRevision.companyDescription` 대신 `keyFeatures`를 읽는다. hit의 `field`에 `keyFeatures`가 나온다.
- 수정해야 할 문서: Confluence 데이터 스키마 productRevision(컬럼 교체·NOT NULL), 백엔드 API 명세서 §6(요청·필수값·상세 응답), §7(승인 소개문 규칙). `2026-10-29-confluence-spec-gaps.md`에 추가했다.

## 확인 필요
- 소비자 상세(`GET /products/{productId}`)에 핵심 특징을 보일지. 보이면 `product`에 컬럼을 더하고 승인 때 옮겨야 한다.
- AI 설명 초안(`/intro-drafts`, backend에 아직 없음)의 입력에 `keyFeatures`를 넣을지.
- 공통 ADR-033이 [제안]이다. 확정되면서 바뀌는 점이 있으면 이 ADR을 대체한다.
