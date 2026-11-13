# 대시보드 응답에 가격 평가 분포 proposed.priceSurvey를 더하고, 기간은 주문 시각으로 센다

- 상태: 확정
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-317(후속 프론트 ROC-201, 평가 저장 ROC-314), 요구사항 FR-039(2026-11-12 MVP 포함 결정), 화면 SCR-023 "가격 평가 분포" 패널, 공통 [ADR-073](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/16482343) 결정 5·확인 필요, 공통 [ADR-076](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/16777242)(이 결정의 공통 기록, 2026-11-12, 제안), 공통 ADR-040 2-4(frontend 제안 `proposed.priceSurvey.{responses,expensiveRate}`), NFR-010, [2026-11-12-price-rating.md](2026-11-12-price-rating.md) · [2026-11-02-dashboard-core-metrics.md](2026-11-02-dashboard-core-metrics.md) · [2026-11-02-dashboard-small-sample.md](2026-11-02-dashboard-small-sample.md) · [2026-11-03-dashboard-judgements.md](2026-11-03-dashboard-judgements.md)

## 배경
ROC-314가 소비자의 가격 평가(비싸다·적절하다·싸다)를 새 표 `"priceRating"`에 저장한다. 공통 ADR-073 결정 5는 "분포 집계·응답률·판정·AI 입력은 ROC-317과 별도 결정으로 미룬다"고 했고, "확인 필요"에 "기준 시각·소표본 처리는 ROC-317에서 정한다"를 남겼다.
대시보드 화면(SCR-023)의 "가격 평가 분포" 패널은 비싸다·적절하다·싸다의 비율과 응답 수를 보여 준다(FR-039, 2026-11-12 MVP 포함). 프론트(ROC-201)가 쓸 응답 계약과 집계 기준을 정해야 했다.
정해야 했던 것: 응답 위치·모양, 기간을 무엇으로 자를지, 응답 단위, 범위(응답률·카테고리 비교), 소표본 기준, 응답이 없거나 데이터 없음일 때 모양, 성능.

## 결정

### 1. 위치·모양: `proposed.priceSurvey`
- `GET /api/v1/company/products/{productId}/metrics` 응답의 `proposed` 끝에 `priceSurvey`를 더한다. 기존 필드는 바꾸지 않는다(하위 호환). 공통 ADR-040 2-4가 제안한 이름 `proposed.priceSurvey`를 따른다.
- 모양: `priceSurvey: { responses, expensiveCount, fairCount, cheapCount, expensiveRate, fairRate, cheapRate, smallSample }`
  - `responses`(long) = 세 수의 합. `expensiveCount`·`fairCount`·`cheapCount`(long) = `rating`이 `expensive`·`fair`·`cheap`인 평가 수.
  - 각 `Rate` = 해당 `Count` ÷ `responses`. 0~1 소수이고 소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거(전환율과 같은 `ConversionRate.of`). `responses`가 0이면 `null`이다(0으로 채우지 않는다).
  - `smallSample`(boolean) = `responses` < 설정 기준값(결정 6).
- 개인 단위 값(소비자 ID·주문 ID)은 넣지 않는다(BR-005). 판정 카드(`price` 등)·AI 입력(`AiInsightInputMapper`)·`categoryBaseline`은 바꾸지 않는다. 가격 카드는 지금처럼 가격 위치와 카테고리 판정으로만 정하고 가격 평가를 쓰지 않는다.

### 2. 기간 기준 = 주문 시각
- 요청 기간(기존 metrics와 같은 KST 날짜 양 끝 포함, 생략하면 운영 기간, 운영 기간과 겹친 부분 `counted`) 안에 **주문 시각** `"virtualOrder"."createdAt"`이 있는 주문 품목 중 이 상품(`productId`) 품목의 평가를 센다. 조건은 `fromInclusive ≤ 주문 시각 < toExclusive`다.
- 평가 제출 시각 `"priceRating"."createdAt"`은 기간 판정에 쓰지 않는다. 주문이 기간 안이면 평가를 기간 뒤에 제출해도 센다. 주문이 기간 밖이면 평가를 기간 안에 제출해도 뺀다.
- 이유: 같은 기간의 가상 구매(`virtual_purchase`, 이벤트 시각 = 주문 시각)와 평가가 같은 기준으로 맞고, 소비자가 늦게 평가해도 값이 바뀌지 않는다.

### 3. 응답 단위 = 평가 행 수
- 주문 품목 단위(`"priceRating"` 한 행)로 센다. 같은 소비자가 같은 상품을 두 주문에서 평가하면 2건이다. 고유 소비자로 줄이지 않는다.

### 4. 범위
- 답별 수·비율·전체 수만 낸다. 응답률(평가한 주문 ÷ 주문)·가격 인식 지수는 내지 않는다.
- 카테고리 비교 값은 내지 않는다. 다른 상품·다른 기업의 평가는 섞지 않는다.

### 5. 응답 없음·데이터 없음
- `priceSurvey`는 늘 객체다. 평가가 없으면 `responses`·각 `Count` 0, 각 `Rate` `null`, `smallSample` `true`다.
- 요청 기간이 운영 기간과 겹치지 않으면 SQL을 부르지 않고 같은 모양이다(core의 데이터 없음 처리와 같다).
- 이 상품의 이벤트(조회·구매)가 없는 "데이터 없음"이어도, 기간이 운영 기간과 겹치면 평가 SQL을 부른다. 평가는 주문 시각 기준이라 이벤트 유무와 무관하게 같은 기간 조건으로 센다. 실제 가상 주문 API는 주문과 함께 구매 이벤트를 남기므로 평가가 있으면 보통 이벤트도 있지만, 코드가 그 가정에 기대지 않게 했다.
- 내린 상품은 운영 기간 끝(내린 날) 뒤의 주문을 세지 않는다(core와 같다).

### 6. 소표본 기준: 새 설정 `rocket.dashboard.small-sample-price-ratings`
- 기본 30. `smallSample = responses < 기준값`이다. 정확히 기준값이면 소표본이 아니고, 응답 0건은 소표본이다(기존 `SmallSampleRule`과 같은 방향).
- 1보다 작으면 기동하지 않는다(`PriceSurveyRule`, 기존 `SmallSampleRule`과 같은 방식).
- 기존 `rocket.dashboard.small-sample-viewers`(고유 조회자 기준)는 건드리지 않고 서로 영향을 주지 않는다. 30건은 팀 합의 전 제안값이라 설정으로 둔다.

### 7. 성능과 SQL
- 새 SQL은 한 번이다(상품·기간 조건). `ProductMetricsQuery.countPriceRatings`.

```sql
select count(*) filter (where r.rating = 'expensive') as expensive,
       count(*) filter (where r.rating = 'fair') as fair,
       count(*) filter (where r.rating = 'cheap') as cheap
from "virtualOrderItem" i
join "priceRating" r on r."virtualOrderId" = i."virtualOrderId" and r."productId" = i."productId"
join "virtualOrder" o on o.id = i."virtualOrderId"
where i."productId" = ?
  and o."createdAt" >= ?
  and o."createdAt" < ?
```
- 경로: 인덱스 경로는 있다. `virtualOrderItem_productId_idx`로 이 상품의 품목을 찾고, 평가는 기본 키 `("virtualOrderId","productId")`로, 주문은 인덱스로 찾는 계획이 순차 탐색을 끈 상태(`enable_seqscan = off`)에서 나온다. `ProductMetricsQueryTests`는 그 강제 계획에서 세 표를 모두 인덱스로 찾는다는 것만 확인한다(행이 적은 테스트 DB에서는 앞선 테스트의 데이터에 따라 플래너가 시작 표를 바꾼다: 품목은 `virtualOrderItem_productId_idx` 또는 `virtualOrderItem_pkey`, 주문은 `virtualOrder_pkey` 또는 `virtualOrder_consumerId_createdAt_idx`).
- 기본 설정의 계획은 평가 표를 한 번 읽는다. 평가 표만으로는 상품 ID로 찾을 인덱스가 없다(기본 키가 주문 ID로 시작한다). 검토 중 합성 데이터(PostgreSQL 17, 주문 30만·품목 약 11.7만·평가 약 3.5만, 상품 300개 균등)에서 기본 설정 `EXPLAIN (ANALYZE, BUFFERS)`는 `priceRating` Seq Scan(상품 ID 필터)·품목 `virtualOrderItem_productId_idx` Bitmap 스캔 + Hash Join·주문 `virtualOrder_pkey`로 약 10ms(9.5ms)였다. 측정은 합성 데이터이고 운영 규모·분포로 확인한 값이 아니다.
- 새 인덱스(V18)는 만들지 않았다. 평가가 수십만 건 규모가 되면 `priceRating("productId","virtualOrderId")` 인덱스(V18)를 다시 판단한다. 마이그레이션 없음.
- `ProductMetricsService`의 지표 SQL 최대 개수가 8개에서 9개로 늘었다(Javadoc 갱신).

### 8. 권한·오류
- 기존 metrics 경로 그대로다(확인 순서·403 `FORBIDDEN_COMPANY` 등). 다른 기업 상품이면 403이고 응답에 분포가 없다.

## 고려한 대안
- 기간을 평가 제출 시각(`"priceRating"."createdAt"`)으로 센다: 고르지 않았다. 같은 기간의 구매·조회와 기준이 달라지고, 소비자가 늦게 평가하면 이미 본 기간의 값이 바뀐다.
- 고유 소비자 기준으로 센다: 고르지 않았다. 평가 한 건이 한 주문 품목의 가격 반응이고, 같은 소비자의 두 번째 구매 평가도 별개 반응이다. 평가 행 수 그대로가 가장 단순하다.
- 응답률(평가한 주문 ÷ 주문)을 함께 낸다: 이번 범위에서 뺐다. 분모(평가 대상 주문 정의)를 따로 정해야 한다(공통 ADR-073 결정 5가 별도 결정으로 미룸).
- 카테고리 비교(같은 카테고리 다른 상품 평가 분포)를 함께 낸다: 고르지 않았다. 다른 상품·다른 기업의 평가를 섞지 않는다. 프론트 패널은 카테고리 비교 값 없이 그린다.
- 기존 소표본 설정(`small-sample-viewers`)을 재사용한다: 고르지 않았다. 센 단위가 다르다(고유 조회자 ↔ 평가 건수). 한 설정을 바꾸면 다른 쪽이 따라 바뀌어 두 기준을 따로 조정할 수 없다.
- 응답이 없을 때 `priceSurvey`를 `null`로 준다: 고르지 않았다. 화면이 객체 유무와 값 유무를 따로 다뤄야 한다. 늘 객체이고 값만 비우면(수 0·비율 `null`·`smallSample` `true`) 다른 `proposed` 필드의 "계산할 수 없는 값은 `null`" 규칙과 맞고 키는 남는다.

## 영향
- 바뀌는 것
  - 응답: `proposed`에 `priceSurvey` 1개 키 추가(기존 키 불변). 설정 1개 `rocket.dashboard.small-sample-price-ratings`(기본 30).
  - 코드: `ProductMetricsResponse.PriceSurvey`·`Proposed.priceSurvey`, `PriceSurveyRule`, `ProductMetricsQuery.countPriceRatings`·`PriceRatingCounts`, `ProposedMetricsBuilder.build`의 인자 하나, `ProductMetricsService`.
  - 테스트: `PriceSurveyRuleTests`, `ProductPriceSurveyApiTests`, `ProductPriceSurveyThresholdApiTests`, `ProductMetricsQueryTests`·`ProductMetricsServiceTests` 추가분, `MetricsTestData`에 평가·주문 도우미.
- 수정한 문서: README(응답 모양·설정·구조), `2026-10-29-confluence-spec-gaps.md`(§10 `proposed.priceSurvey` 행).
- 후속 작업: 프론트 ROC-201(패널 연동).
- 이 결정은 AI 인사이트 입력에 영향이 없다(`AiInsightInputMapper` 불변). 이 값을 AI 입력에 넣을지는 별도 결정이다.

## 확인 필요
- ~~공통 ADR 기록~~ → 공통 [ADR-076](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/16777242)(2026-11-12, 제안)으로 기록했다. ADR-073 확인 필요 항목 "기준 시각·소표본 처리"를 닫는다고 ADR-073 상태에도 표시했다. 팀 확인 뒤 확정으로 바꾼다.
- 백엔드 API 명세서 §10: `proposed.priceSurvey` 필드를 명세에 반영한다(`2026-10-29-confluence-spec-gaps.md`에 행을 더했다).
- 프론트 ROC-201(강태훈)에 카테고리 비교 값이 없다는 점과 응답 없음 모양(수 0·비율 `null`·`smallSample` `true`)을 알린다.
- ~~FR-039 MVP 포함 결정의 공통 ADR 기록이 없다~~ → 공통 [ADR-076](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/16777242) 결정 0으로 기록했다. 요구사항 정의서 FR-039(Should 표기)와 백엔드 API 명세서 §10은 아직 고치지 않았다.
