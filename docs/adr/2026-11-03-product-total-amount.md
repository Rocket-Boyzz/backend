# 상품 전체 중량(totalAmount)·단위(amountUnit) 저장·승인 반영, 카테고리 amountUnit

- 상태: 확정
- 날짜: 2026-11-03
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-180, ROC-159(조승현 댓글 2026-11-02, 가격 통계 산식), ROC-123(가격 통계 API), ai 저장소 PR #60 `docs/data/category-price-stat.md` 5절, 공통 ADR-041 [제안](Confluence「ADR 2026-11-03」 https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/9207810, 이 결정을 다른 파트에 알리는 공통 기록)·ADR-035, `2026-10-29-product-draft-api.md`, `2026-11-03-revision-key-features.md`, `2026-10-29-product-review-submit-approve.md`, `2026-11-03-category-list-api.md`, `2026-10-29-confluence-spec-gaps.md`

## 배경
카테고리 가격 참고 통계(ROC-159·ROC-123)는 같은 세부 카테고리의 상품을 **100g(ml)당 가격**으로 비교한다.

```
100g당 가격 = 판매 가격 ÷ 전체 중량 × 100
```

그러려면 상품마다 전체 중량이 있어야 한다. 묶음은 합계다(120g×5 → 600). 단위는 세부 카테고리마다 하나다(아이스크림만 ml, 나머지 g).
ai 저장소 PR #60 5절은 `category.amountUnit`, `product`·`productRevision`의 `totalAmount`·`amountUnit`을 제안했고, 사용자가 이 이름과 아래 규칙을 확정했다.
- 기업은 전체 중량을 필수로 입력하고 단위는 고르지 않는다. 고른 세부 카테고리의 단위로 고정된다.
- 기존 수정본·기존 상품에는 값이 없을 수 있고, 통계는 `totalAmount IS NOT NULL`인 상품만 쓴다.

## 결정

### 이름
- 컬럼·JSON 필드 이름은 `totalAmount`·`amountUnit`이다(사용자 결정).
- `virtualOrder.totalAmount`(가상 주문 합계, 원)와 이름이 같지만 그대로 둔다.
  - 표가 다르고(`virtualOrder` / `product`·`productRevision`), API 응답에서도 주문 응답과 수정본·상품 응답에 따로 나온다. 한 객체 안에서 두 뜻이 섞이지 않는다.
  - ai 저장소의 산식 문서(PR #60)와 데이터 적재가 이미 이 이름을 쓴다. 이름을 바꾸면 세 저장소의 문서·코드를 함께 고쳐야 한다.
  - 단위가 `amountUnit`에 따로 있어 `totalAmount`가 금액이 아니라 양이라는 것이 짝으로 드러난다.

### 스키마 (V8 `V8__product_total_amount.sql`)
- 맨 앞에 `set local lock_timeout = '5s'`(V5~V7과 같음).
- `category."amountUnit"`: `text not null default 'g'`, CHECK `"category_amountUnit_check"` `in ('g','ml')`. 아이스크림(`"naverCategoryCode" = '50023080'`)만 `ml`로 바꾼다. 행이 없으면 아무 일도 없다.
- `productRevision`·`product`에 같은 두 컬럼을 더한다. 둘 다 **NULL 허용**이다.
  - `"totalAmount" numeric(10,2)`, CHECK `"<표>_totalAmount_check"` `> 0`.
  - `"amountUnit" text`, CHECK `"<표>_amountUnit_check"` `in ('g','ml')`.
  - 짝 CHECK `"<표>_totalAmount_amountUnit_check"`: `("totalAmount" is null) = ("amountUnit" is null)`. 둘 다 있거나 둘 다 없다.
- 기존 수정본·상품은 채우지 않는다(NULL). 기존 상품은 데이터 적재(ai 저장소 쪽)가 상품명의 용량 표기로 채운다.
- 컬럼 comment를 V1 형식으로 달고, `productRevision` 표 comment의 "승인 때 옮기는 컬럼"에 두 컬럼을 더했다.
- 컬럼 수: 131 → 136(`SchemaMigrationTests`). 외래 키는 없어 관계 수는 25 그대로.
- 번호: `git fetch` 뒤 origin/develop(5dcac87)·모든 원격 브랜치·열린 PR(#110)에 V8 이상이 없음을 확인하고 V8을 썼다.

### API
1. `POST /product-drafts/{productDraftId}/revisions` 요청에 `totalAmount`(JSON 숫자)를 받는다.
   - 400 `REQUIRED_FIELD_MISSING`: 키 없음·`null`이면 누락이다. `details.fields` 순서는 `name`·`categoryId`·`price`·`totalAmount`·`unitLabel`·`keyFeatures`·`description`·`mainProductImageId`. 본문이 없으면 여덟 항목 모두. 안내 문구 "전체 중량을 입력해 주세요."
   - 400 `INVALID_INPUT`(field `totalAmount`): 숫자가 아님(문자열 `"600"`·빈 문자열·불리언·배열·객체), 0 이하, 소수 셋째 자리 이상(뒤쪽 0은 빼고 센다. `600.50`은 통과, `600.001`은 오류), `99999999.99` 초과. 안내 문구 "전체 중량은 0보다 크고 99999999.99 이하인 숫자(소수 둘째 자리까지)로 입력해 주세요."
   - 검증 위치는 `price`·`categoryId`의 정수 검사와 같은 단계(`2026-10-29-product-draft-api.md` 순서 3)다. 셋이 함께 틀리면 `categoryId`·`price`·`totalAmount` 순서로 모두 담는다. 필수값 누락보다 뒤, 테스트 가격(`INVALID_TEST_PRICE`)보다 앞이다. 0 이하도 이 단계의 `INVALID_INPUT`이다(가격처럼 별도 코드를 만들지 않았다).
   - 지수 표기(`6e2`)는 같은 값의 숫자로 받는다. 가격은 정수만 받아 `1e2`를 거부하지만, 전체 중량은 소수라 표기를 따지지 않는다.
   - 숫자는 double을 거치지 않고 입력한 글자 그대로의 소수로 읽는다(`ExactDecimalNodeDeserializer`). double로 읽으면 `1.0000000000000000001`이 `1`로 통과하고 `1e400`이 무한대가 된다.
   - 저장은 `numeric(10,2)` 값(scale 2) 그대로다. 반올림하지 않는다(소수 셋째 자리 이상은 저장 전에 거부).
2. `amountUnit`은 요청으로 받지 않는다. 저장할 때 고른 세부 카테고리의 `category.amountUnit`을 복사해 수정본에 저장한다. 요청에 `amountUnit`이 와도 다른 알 수 없는 필드처럼 무시한다.
3. 진열 요청(`submit`)의 필수 정보 재확인(400 `REQUIRED_FIELD_MISSING`)에 `totalAmount`(NULL이면 누락)를 더한다. `details.fields` 순서는 `name`·`totalAmount`·`unitLabel`·`keyFeatures`·`description`·`mainProductImageId`(저장의 순서에서 저장 때만 보는 `categoryId`·`price`를 뺀 것). V8 전에 저장한 수정본은 다시 저장해야 진열 요청할 수 있다. `amountUnit`은 짝 CHECK로 함께 있으므로 따로 보지 않는다.
4. 승인 때 `product.totalAmount`·`amountUnit` = 심사 대상 수정본 값 그대로다. V8 전에 진열 요청해 이미 심사 대기 중이던 수정본을 승인하면 둘 다 NULL로 진열된다(테스트 상품은 가격 통계 표본이 아니라 통계에는 영향이 없다).
5. 응답
   - `GET /product-drafts/{id}`의 `latestRevision`과 운영자 심사 상세 `revision`에 `totalAmount`·`amountUnit`을 더한다(`price` 바로 뒤, 필드 11개 → 13개). V8 전 수정본은 둘 다 `null`.
   - `totalAmount`는 JSON 숫자이고 뒤쪽 0과 지수 표기가 없다(600.00 → `600`, 600.50 → `600.5`). DB 값(scale 2)에 `stripTrailingZeros`를 하고, scale이 음수가 되면(600 → 6E+2) `setScale(0)`으로 되돌린다(`RevisionResponse.plain`). Jackson은 BigDecimal을 `toString`으로 쓰는데, scale 0~2인 값은 지수 표기가 나오지 않는다. 전역 Jackson 설정(`WRITE_BIGDECIMAL_AS_PLAIN`)은 바꾸지 않았다.
   - `GET /categories` 항목에 `amountUnit`을 더한다(필드 7개 → 8개, 맨 뒤). 등록 화면은 고른 세부 카테고리의 `amountUnit`을 전체 중량 입력란의 단위로 보인다.
   - 수정본 저장 응답(201 `{ id, revisionNo, productCheck, createdAt }`)과 장보기 상품 응답은 바꾸지 않았다(장보기는 이번 범위가 아니다).

## 고려한 대안
- `netContent`(순중량·내용량): 식품 표시 용어에 가깝지만, 묶음 합계(120g×5 → 600)라는 뜻이 "한 개의 내용량"으로 읽힐 수 있고, ai 저장소 문서·적재가 이미 `totalAmount`를 쓴다.
- `totalWeight`: ml(아이스크림)을 담지 못한다. 부피 단위가 있는데 "무게"라는 이름은 맞지 않는다.
- `virtualOrder.totalAmount`와 겹치지 않게 다른 이름으로 바꿈: 표·응답이 달라 섞일 일이 없고, 바꾸면 세 저장소를 함께 고쳐야 해 고르지 않았다(사용자 결정).
- 기업이 단위를 고르게 함(`amountUnit`을 요청으로 받음): 같은 세부 카테고리 안에서 단위가 섞이면 100g당 가격을 비교할 수 없다. 카테고리 단위로 고정했다.
- 수정본·상품 컬럼을 NOT NULL로: 기존 수정본·상품(밀키트 2개처럼 용량 표기가 없는 기존 상품 포함)을 채울 값이 없다. NULL 허용 + 짝 CHECK로 두고, 통계는 NOT NULL만 쓴다.
- 0 이하를 별도 코드(가격의 `INVALID_TEST_PRICE` 같은 `INVALID_TOTAL_AMOUNT`)로: 명세에 없는 코드를 만들지 않는 규칙(`2026-10-29-product-draft-api.md`)대로 `INVALID_INPUT` + fields로 했다.
- 소수 셋째 자리를 반올림해 저장: 기업이 입력한 값과 저장 값이 달라진다. 가격을 잘라 저장하지 않는 규칙과 맞춰 거부했다.
- 전역 Jackson 설정(`USE_BIG_DECIMAL_FOR_FLOATS`, `WRITE_BIGDECIMAL_AS_PLAIN`)을 켬: 다른 API의 숫자 처리까지 바뀐다. 이 필드에만 적용했다.

## 영향
- 바뀌는 것: V8 마이그레이션, `Category`·`CategoryItem`, `ProductRevision`·`RevisionContent`, `Product`(`listUpcoming` 인자), `ProductDraftService`(필수값·형식 검사·단위 복사), `ProductReviewService`(승인 복사·진열 요청 재확인), `RevisionResponse`, `common/web/ExactDecimalNodeDeserializer`(새 파일), 테스트(`ProductTotalAmountMigrationTests` 새 파일, 수정본을 만드는 테스트 준비 코드·BDD 연결 코드가 `totalAmount`를 넣음), README, `docs/db-schema.html`.
- **배포 주의**: V8은 NULL 허용 컬럼만 더하고 기존 컬럼을 바꾸지 않는다. V8 뒤에도 옛 인스턴스의 수정본 저장·승인은 실패하지 않는다(새 컬럼은 NULL). 대신 옛 인스턴스가 그 사이 저장한 수정본은 새 인스턴스에서 진열 요청하면 400 `REQUIRED_FIELD_MISSING`(`totalAmount`)이 되어 다시 저장해야 하고, 옛 인스턴스가 승인한 상품은 `totalAmount`가 NULL로 남는다. 옛 인스턴스를 멈춘 뒤 새 인스턴스를 띄우면 이런 데이터가 생기지 않는다. 되돌릴 때는 새 컬럼만 지우면 된다.
- 배포 뒤 기업 영향: V8 전에 저장한 수정본(진열 요청 전)은 전체 중량을 넣어 다시 저장해야 진열 요청할 수 있다.
- frontend(강태훈): 수정본 저장 요청에 `totalAmount`(숫자, 필수)를 보낸다. 단위는 `GET /categories`의 세부 카테고리 `amountUnit`을 보인다(보내지 않는다). `REQUIRED_FIELD_MISSING`·`INVALID_INPUT`의 `details.fields`에 `totalAmount`가 나온다. `latestRevision`·심사 상세 `revision`에 `totalAmount`·`amountUnit`이 있고 V8 전 수정본은 `null`이다.
- 데이터(조승현): 표본 조건 `totalAmount IS NOT NULL AND amountUnit = category.amountUnit`을 그대로 쓸 수 있다. 기존 상품 적재는 `product."totalAmount"`·`"amountUnit"`을 함께 넣어야 한다(짝 CHECK). 카테고리 시드는 아이스크림 행에 `amountUnit = 'ml'`을 넣어야 한다(V8의 update는 V8 적용 시점에 있던 행만 바꾼다).
- 수정해야 할 문서: Confluence 데이터 스키마 category·product·productRevision, 백엔드 API 명세서 §5(카테고리 항목), §6(수정본 저장 요청·필수값·형식 오류, 상세 응답, 진열 요청 재확인), §7(승인 복사, 심사 상세 revision). `2026-10-29-confluence-spec-gaps.md`에 추가했다.

## 확인 필요
- ~~`categoryPriceStat`의 가격 칸 이름(예: `medianPricePer100`)과 가격 통계 응답에 단위를 넣는 방식(ai PR #60 5절·8절, ROC-123).~~ → 해소(ROC-123): V9에서 `medianPrice`를 더하고 `refLowPrice`·`refHighPrice`는 이름을 둔 채 100g(ml)당 25%·75% 분위수로 뜻을 바꿨다. 응답에는 `amountUnit`을 더했다(`2026-11-03-category-price-stats.md`).
- 장보기 상품 응답(`GET /products`·`/products/{productId}`)에 전체 중량·단위를 보일지. 이번 범위가 아니다.
- 기업이 수정본마다 다른 세부 카테고리를 고르면 단위가 바뀔 수 있다(g ↔ ml). 저장할 때마다 그 시점 카테고리 단위를 복사하므로 수정본 안에서는 맞지만, 화면이 카테고리를 바꿀 때 입력한 중량을 그대로 둘지는 프론트가 정한다.
- 카테고리 시드(ROC-155·170)가 V8 뒤에 들어오면 아이스크림 행의 `amountUnit`을 시드가 넣어야 한다.
