# 카테고리 네이버 코드 NOT NULL·UNIQUE: V11은 기존 데이터를 고치지 않고, 코드가 없거나 겹치면 실패한다

- 상태: 확정 (저장소 결정. 근거인 공통 ADR-032는 아직 제안, 확정은 ROC-170)
- 날짜: 2026-11-06
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-227(이 작업), ROC-170(ADR-032 확정, 조승현), ROC-155(카테고리 통일·시드 적재, 조승현), 공통 ADR-032(2026-10-30, 제안)·ADR-023, [2026-11-03-category-list-api.md](2026-11-03-category-list-api.md), [2026-11-04-idea-analysis.md](2026-11-04-idea-analysis.md), [2026-10-29-confluence-spec-gaps.md](2026-10-29-confluence-spec-gaps.md)

## 배경
카테고리는 이름이 아니라 네이버 쇼핑 분야 코드(`category."naverCategoryCode"`)로 찾는다.
- 1차 분석: AI에 보낼 세부 카테고리 후보와 AI 분류 결과가 코드로 이어진다.
- 네이버 트렌드: 합성어 조회가 분류된 세부 카테고리의 코드로 데이터랩을 부른다.
- 기존 상품 적재·카테고리 시드: 코드로 `category.id`를 찾고, 코드 기준 upsert(`on conflict ("naverCategoryCode")`)로 넣는다.

V1 스키마는 이 컬럼이 NULL을 허용하고 UNIQUE가 없다. 그래서 다음 문제가 있었다.
- 코드 없는 세부 카테고리는 1차 분석 후보에서 오류 없이 빠진다.
- 같은 코드가 두 행이면 AI 접수가 400이 된다(backend가 뒤쪽 행을 빼고 WARN을 남겨 막고 있었다). 적재도 어느 카테고리인지 모호하다.
- 코드 기준 upsert가 "ON CONFLICT에 맞는 UNIQUE 제약이 없다"로 실패한다(ADR-032가 2026-10-30에 확인).

공통 ADR-032 결정 1(제안)이 NOT NULL·UNIQUE를 정했고, 이 작업은 그 부분만 backend에 반영한다.

## 결정
1. **V11** `V11__category_naver_code_not_null_unique.sql`
   - `"naverCategoryCode"` NOT NULL.
   - UNIQUE 제약 `category_naverCategoryCode_key`. 코드 기준 upsert의 대상이다.
   - CHECK `category_naverCategoryCode_check`: `btrim("naverCategoryCode") <> ''`. 빈 문자열·공백뿐인 값도 "코드 없음"이라 막는다.
   - 컬럼 설명을 고친다(V1의 "NULL이면 외부 분석 불가로 표시"는 더 이상 맞지 않다).
2. **기존 데이터는 고치지 않는다.** 코드가 없거나(NULL·공백) 겹치는 행이 하나라도 있으면 그 수(`missing=…`, `duplicated=…`)를 알리며 실패하고 V10에 머문다(트랜잭션이라 바뀐 것이 없다). 올바른 코드는 사람이 정해야 하므로 마이그레이션이 임의 값을 넣거나 행을 지우지 않는다. 찾는 SQL은 마이그레이션 주석에 있다.
3. `lock_timeout` 5초(V9와 같다). 제약을 거는 동안 `category`가 잠긴다.
4. **카테고리 데이터 시드(49개)는 이 작업에 넣지 않는다.** 원본(`product_preprocessing_data_v2/category.csv`)의 코드를 팀원이 확인하는 중이라, 확인 뒤 별도 작업(ROC-155)으로 넣는다.
5. **코드**
   - `Category` 엔티티의 `naverCategoryCode`를 `@Column(nullable = false, unique = true)`로 표시한다(`ddl-auto=validate`는 제약을 비교하지 않으므로 표시용).
   - 1차 분석의 후보 거르기(코드 없음·겹침 제외)는 DB가 막더라도 방어로 남긴다. 주석만 고친다.
   - 카테고리 목록 응답 `naverCategoryCode`는 이제 `null`이 아니다(필드·모양은 그대로).

## 고려한 대안
- **NULL은 허용하고 UNIQUE만 건다**(ADR-032 검토 대안): 코드 없는 서비스 전용 카테고리를 둘 수 있지만, 1차 분석 후보에서 빠지는 문제가 남는다. 지금 목록은 모든 카테고리에 코드가 있어 NULL을 허용할 이유가 없다.
- **마이그레이션이 코드 없는 행에 임시 값을 넣거나, 겹치는 행을 지운다**: 틀린 코드로 트렌드를 조회하거나 상품이 가리키는 카테고리를 지울 수 있다. 실패시키고 사람이 고치게 했다.
- **공백 CHECK 없이 NOT NULL만**: `''`가 들어가면 NULL과 같은 문제가 난다(1차 분석은 이미 공백을 코드 없음으로 본다).
- **시드와 한 마이그레이션으로**: 코드 확인을 기다려야 해 제약까지 늦어진다. ADR-032 미정 사항("마이그레이션 하나로 할지 둘로 나눌지")에 대해 둘로 나눴다.

## 영향
- 바뀌는 것: V11, `Category`, `CategoryItem`·`IdeaAnalysisService` 주석, 문서(README, `docs/db-schema.html`, 이 ADR, category-list-api ADR, spec-gaps).
- 테스트
  - `CategoryNaverCodeMigrationTests`(새): NULL·공백·중복 거절, 코드 기준 upsert, V10 데이터가 깨끗하면 적용·그대로, 코드 없음 2·중복 1이면 수를 알리며 실패하고 바뀐 것 없음.
  - `IdeaAnalysisServiceCategoryTests`(새): 카테고리 데이터가 없으면 AI를 부르지 않고 503. 원래 API 테스트는 공유 DB의 코드를 모두 NULL로 바꿔 확인했는데 V11 뒤에는 그렇게 할 수 없어 저장소를 흉내 낸 단위 테스트로 옮겼다.
  - 카테고리를 넣는 테스트 데이터(28개 파일)에 겹치지 않는 코드(`'T-' || gen_random_uuid()`)를 넣었다.
  - `ProductTotalAmountMigrationTests`의 "코드 없는 카테고리" 확인은 V8 당시의 동작이라 V8까지만 적용한다.
  - 카테고리 목록·1차 분석 접수 테스트에서 코드 없는 행을 전제로 한 부분을 고쳤다(대·중분류는 코드가 있어도 보내지 않음은 그대로 확인).
- TC 시나리오 없음: ROC-227 — 카테고리 네이버 코드는 비우거나 겹칠 수 없다.
- **배포**: dev RDS 등 기존 DB에 코드가 없거나 겹치는 카테고리가 있으면 V11이 실패해 앱이 기동하지 않는다. 배포 전에 마이그레이션 주석의 SELECT 두 개로 확인한다(ADR-032 미정 "dev RDS 카테고리에 NULL·중복 코드가 있는지").
- 수정해야 할 문서(다른 사람 문서라 목록만): Confluence 데이터 스키마의 `naverCategoryCode` 설명(NULL 허용)과 '남은 결정', 백엔드 API 명세서 §5(`naverCategoryCode` null 가능 문구), 공통 ADR-032 상태(결정 1 반영).

## 확인 필요
- ADR-032 확정(ROC-170). 팀이 "NULL 허용 + UNIQUE"로 바꾸면 V12로 NOT NULL을 푼다.
- 카테고리 시드(ROC-155)와 화면 표시 이름은 ADR-032 미정 그대로다.
