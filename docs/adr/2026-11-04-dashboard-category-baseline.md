# 상품 지표의 카테고리 비교 proposed.categoryBaseline과 판정 카드 category·price: 같은 세부 카테고리 기존·다른 기업 테스트 상품 평균, 가격 먼저 점검

- 상태: 확정 (저장소 결정. 공통 ADR-049·029는 아직 제안이고, 두 ADR이 정하지 않은 항목(응답 필드 이름·판정 코드·문구(임시)·기준값 설정·미정 항목 처리)은 이 ADR에서 정했다). 응답 모양에 두 평균의 95% 구간 `conversionInterval`을 더함(→ [2026-11-05-category-baseline-interval.md](2026-11-05-category-baseline-interval.md), ROC-205). 일부 대체됨(→ [2026-11-09-insight-input-test-products.md](2026-11-09-insight-input-test-products.md)): 테스트 상품 평균 AI 입력
- 날짜: 2026-11-04
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-199(이 작업), ROC-138(대시보드 서버 판정, [`2026-11-03-dashboard-judgements.md`](2026-11-03-dashboard-judgements.md)), ROC-161(카테고리 비교 범위 결정), ROC-187(AI 입력, [`2026-11-04-insight-input.md`](2026-11-04-insight-input.md)), 공통 ADR-049(ADR 2026-11-04, 제안: 카테고리 비교 대상·평균 산식)·ADR-029(제안: 카테고리 대비·가격 검토 판정)·ADR-023(제안: 상위 카테고리 보정)·ADR-037(배수 자릿수)·ADR-040(제안: `proposed`·판정 카드 key), frontend `src/pages/dashboard/dashboardTypes.ts`(`categoryBaseline`·`ServerJudgement`), ai `docs/api/insight-input.md` 4·5·6절, [`2026-10-29-confluence-spec-gaps.md`](2026-10-29-confluence-spec-gaps.md)

## 배경
ROC-138은 `proposed.categoryBaseline`(카테고리 대비)과 판정 카드 `category`·`price`를 "ROC-161이 정해지지 않아" 넣지 않았다. ROC-161이 정해져(공통 ADR-049 제안, 사용자 결정 2026-11-04) 이번에 더한다. 함께 ai `insight-input.md`가 "ROC-161 뒤"로 남겨 둔 비교 지표 2개를 AI 입력에 더한다.

ADR-049가 정한 것:
- 비교 대상은 보고 있는 테스트 상품과 같은 세부 카테고리(depth 3)의 (a) 기존 상품 평균, (b) 다른 기업 테스트 상품 평균(자사 상품·보고 있는 상품 제외). 상품별 값은 비공개이고 평균만 낸다.
- 테스트 상품 평균은 자사 외 다른 기업이 2곳 이상일 때만 낸다.
- 평균 = Σ상품별 고유 구매자 ÷ Σ상품별 고유 조회자. 기간은 대시보드에서 고른 기간. 대상 상품은 계산 시점 `status = 'listed'`만.
- 각 평균은 Σ고유 조회자 30명 미만이어도 값·조회자 수는 보이고 판정만 보류한다.
- 응답은 `proposed.categoryBaseline`을 넓혀 담고 명세 §10의 `comparison`은 쓰지 않는다. 조회 때마다 계산하고 저장하지 않는다. 마이그레이션은 필요 없다.

ADR-029가 정한 것: 카테고리 대비는 상품 윌슨 구간 하한 > 기존 평균이면 높음, 상한 < 기존 평균이면 낮음. 가격 검토는 반응 낮음 + 가격 위치 +15% 이상.

## 결정

### 사용자 결정 (2026-11-04, 문주현)
1. **응답 모양** `proposed.categoryBaseline`(frontend `categoryBaseline`에 `uniqueViewers`·`smallSample`·`testProducts`를 더한 것). 상품 개수(N개)는 넣지 않고, 최상위 `comparison`도 만들지 않는다.
2. **category 판정**은 기존 상품 평균과만 비교한다(테스트 상품 평균은 보여 주기만 한다). 반올림 전 값으로 상품 윌슨 하한 > 기존 평균이면 `higher`/positive/"높음", 상한 < 기존 평균이면 `lower`/caution/"낮음", 그 밖은 `similar`/neutral/"비슷". 상품 `core`가 소표본이거나, 기존 평균의 Σ고유 조회자가 30명 미만이거나, 기존 평균을 낼 수 없으면 `insufficient`/neutral/"판정 보류".
3. **price 판정**: category가 `lower`이고 `pricePosition.diffRate`(반올림 전) ≥ 새 설정 `rocket.dashboard.price-check-diff-rate`(0.15)이면 `check_price`/caution/"가격 먼저 점검". category가 `insufficient`이거나 `pricePosition`이 `null`이면 `insufficient`/neutral/"판정 보류". 그 밖은 `no_signal`/neutral/"점검 신호 없음". 가격 평가("비싸다" 응답 비율, FR-039)는 쓰지 않는다.
4. **AI 입력**: ai 명세 이름 그대로 기존 평균 지표 2개를 더한다(값이 없으면 키 생략). 테스트 상품 평균은 ai 명세에 없어 넣지 않는다. 판정 카드는 `proposed.judgements` 그대로라 자동 포함된다.

### 응답 모양
```json
"categoryBaseline": {
  "categoryName": "파이/케익",
  "conversionRate": 0.2,
  "conversionInterval": { "lower": 0.133, "upper": 0.289 },
  "uniqueViewers": 100,
  "smallSample": false,
  "ratio": 1.25,
  "judgement": { "code": "similar", "tone": "neutral", "label": "비슷" },
  "testProducts": { "conversionRate": 0.2, "conversionInterval": { "lower": 0.112, "upper": 0.33 }, "uniqueViewers": 50, "smallSample": false }
}
```
- `conversionInterval`(두 평균 모두, ROC-205에서 추가): 평균과 같은 합으로 낸 윌슨 95% 구간. 계산·반올림·`null` 규칙과 합으로 내도 되는지에 대한 판단은 [2026-11-05-category-baseline-interval.md](2026-11-05-category-baseline-interval.md).
- `categoryName`: 보고 있는 상품의 세부 카테고리 이름.
- `conversionRate`: 기존 상품 평균 = Σ상품별 고유 구매자 ÷ Σ상품별 고유 조회자. 0~1, `ConversionRate`(소수 셋째 자리 HALF_UP 한 번, 끝 0 제거). 기존 상품 Σ고유 조회자가 0이면 `null`(기존 평균을 낼 수 없음).
- `uniqueViewers`: 기존 상품 Σ고유 조회자. `smallSample`: 이 값이 소표본 기준(설정 `small-sample-viewers`, 30명) 미만이면 `true`(정확히 30명은 `false`). **값은 소표본이어도 싣고 판정만 보류한다.**
- `ratio`: 이 상품 전환율 ÷ 기존 평균. 정확한 분수 (상품 구매자 × 기존 조회자) ÷ (상품 조회자 × 기존 구매자)를 **소수 둘째 자리** HALF_UP 한 번 반올림하고 끝 0을 지운다(`ConversionRate.times`). 이 상품 조회자가 0명이거나 기존 평균이 없거나 0이면 `null`.
- `judgement`: `{ code, tone, label }`. 판정 카드 `category`의 `judgement`와 같은 값이다.
- `testProducts`: 다른 기업 테스트 상품 평균 `{ conversionRate, uniqueViewers, smallSample }`. 조회자가 있는 다른 기업의 테스트 상품이 2곳 미만이면 `null`(키는 남는다). 보여 주기만 하고 판정에는 쓰지 않는다. 같은 소표본 기준을 쓴다.
- 상품별·기업별 값, 상품 개수, 기업 수, 소비자 ID는 응답과 로그에 넣지 않는다.
- `categoryBaseline`이 `null`인 경우(키는 남는다): 상품에 카테고리가 없거나, 카테고리가 세부 카테고리(depth 3)가 아니거나, 고른 기간이 운영 기간과 겹치지 않을 때. 이때 SQL을 부르지 않는다. 비교할 기존 상품이 없거나 이벤트가 없으면 `null`이 아니라 객체이고 `conversionRate`·`ratio`가 `null`, `uniqueViewers` 0, `smallSample` `true`, `judgement` `insufficient`다.
- **ratio 자릿수**: 처음 제안은 `ConversionRate`와 같은 셋째 자리였지만 둘째 자리로 정했다(이유는 아래 「ratio를 둘째 자리로 한 이유」).

### 비교 상품과 기간 (ADR-049 미정 항목을 정한 것)
- **카테고리 기준**: 비교 상품은 보고 있는 상품의 `product.categoryId`와 같은 `product."categoryId"`를 가진 상품이다(이벤트의 `categoryId`가 아니라 상품 행 기준. 이벤트 `categoryId`는 기록 시점의 상품 카테고리라 같지만 SQL은 인덱스를 타려고 이벤트 쪽에도 같은 조건을 건다). ADR-023(상위 카테고리 보정)은 적용하지 않는다. 기존 상품의 최소 상품 수 기준은 두지 않는다(30명 기준만).
- **기존 상품** = `productType = 'existing'`이고 계산 시점 `status = 'listed'`. **테스트 상품** = `productType = 'upcoming'`이고 `status = 'listed'`이고 `companyId`가 요청 기업이 아닌 것. 보고 있는 상품도 자사 상품이라 빠진다. 내린(hidden) 상품은 이벤트가 남아 있어도 뺀다.
- **기간**: 응답 `range`와 같은 시각 범위(운영 기간과 겹친 고른 기간, KST 날짜 양 끝 포함). 이 상품의 데이터 없음(조회·구매 0건)이어도 고른 기간이 운영 기간과 겹치면 계산한다(기존 평균은 이 상품 데이터와 무관한 참고 값이라서. 이때 `ratio`는 `null`, 판정은 보류). 겹치지 않으면 `null`이다(기존 `proposed`가 SQL 없이 빈 값을 내는 관례와 같다).
- **상품별로 센 뒤 합한다**: 상품마다 고유 조회자(`product_view`)·고유 구매자(`virtual_purchase`, core의 `uniqueBuyers`와 같은 정의: 조회 없는 구매도 센다)를 센 뒤 유형별로 합한다. 같은 소비자가 상품 둘을 봤으면 두 번 센다(ADR-049의 "Σ상품별" 정의 그대로).
- **다른 기업 2곳 판정**: 기간 안 고유 조회자가 1명 이상인 테스트 상품의 서로 다른 `companyId`가 2곳 이상일 때만 `testProducts`를 낸다. 조회자가 0명인 기업은 평균(조회자 합)에 기여하지 않아 기업 수에 세면 실제로는 한 기업의 값이 그대로 드러나기 때문이다. 이 기준 수 2는 개인정보 규칙이라 설정이 아니라 상수(`CategoryComparison.MIN_TEST_COMPANIES`)다.
  - 조회자 없이 구매만 있는 기업의 구매자는 `testBuyers` 합에 들어간다(상품별 Σ고유 구매자). 기업 수에는 세지 않는다.

### SQL 하나 (`ProductMetricsQuery.countCategoryBaseline`)
- `candidates`: 같은 `product."categoryId"`, `status = 'listed'`, 기존 상품이거나 요청 기업이 아닌 기업의 테스트 상품. → `product_categoryId_status_idx`.
- `perProduct`: 후보 상품의 `product_view`·`virtual_purchase`를 상품별 `count(distinct "consumerId") filter (…)`로 센다. 이벤트는 `behaviorEvent ("categoryId", "eventType", "occurredAt")` 인덱스로 한 번 읽고 후보와 상품 ID로 잇는다. 조건 컬럼에 함수·형 변환을 씌우지 않는다.
- 바깥: 유형별 합(`existingViewers`·`existingBuyers`·`testViewers`·`testBuyers`)과 조회자가 1명 이상인 테스트 상품의 서로 다른 기업 수(`testCompanies`). 기업 ID는 합계로만 쓰고 돌려주지 않는다. 행이 없으면 모두 0이다.
- 같은 REPEATABLE READ 읽기 전용 트랜잭션 안에서 다른 지표 SQL과 같은 스냅샷을 본다. `ProductMetricsQueryTests`가 실제 행으로 값을 확인하고(자사·내린 상품·다른 카테고리·기간 밖 이벤트 제외) `EXPLAIN`으로 두 인덱스 사용과 `Seq Scan` 없음을 확인한다.

### 판정 클래스 (`dashboard/service`, Spring과 분리)
| 클래스 | 역할 |
|---|---|
| `CategoryBaselineRule` | 카테고리 대비 판정(`Code`: `HIGHER`·`LOWER`·`SIMILAR`·`INSUFFICIENT`)과 `ratio`. 하한·상한 경계가 정확히 기존 평균이면 `SIMILAR`다 |
| `PriceCheckRule` | 가격 검토 방향 판정(`Code`: `CHECK_PRICE`·`NO_SIGNAL`·`INSUFFICIENT`). 설정 기준 0 미만이면 기동 실패 |
| `PriceReading` | `pricePosition`과 그 정확한 분수(가격 × 100, 중앙값 × 중량). 응답 `diffRate`는 반올림 값이라 "반올림 전 값으로 비교"하려고 분수를 함께 들고 있다. `PricePositionCalculator.calculate`가 `PricePosition` 대신 이것을 돌려준다 |
| `CategoryComparison` | SQL 값(`CategoryBaselineCounts`) → 기존·테스트 합. 다른 기업 2곳 미만이면 `tests`가 `null` |
| `JudgementLabels` | 카드 label·basis 문구(임시). 기존 규칙대로 한 곳에 모았다 |
| `ProposedMetricsBuilder` | `build(counts, previousCounts, comparison, trend, weekTrend, segments, price)`. 새 인자 `comparison`·`price`(`PriceReading`)로 `categoryBaseline`과 카드 5장을 만든다 |

비교는 모두 **반올림 전 값**으로 한다: 상품 구간은 `WilsonInterval.lower()`·`upper()`(구매자를 조회자 수로 자른 구간, 임시 규칙 1), 기존 평균은 고유 수의 나눗셈 그대로, 가격 차이는 분수를 곱해 비교한다(예: 중앙값 1,863원·2,000g 상품은 42,849원이 정확히 +15%라 "점검", 42,848원은 +14.9973%라 응답 `diffRate`가 `0.15`로 보여도 "점검 신호 없음").

### 판정 카드 5장
순서 `sample` → `category` → `trend` → `target` → `price`(ADR-040 key 순서). 카드 수가 늘어 `trend`가 `judgements[2]`, `target`이 `[3]`이 됐다(기존 코드는 key로 찾아야 한다). `category`의 `judgement`는 `categoryBaseline.judgement`와 같다. `basis`에는 응답에 있는 값과 설정 기준값만 쓰고(ai#67 6절), 퍼센트는 응답 값 × 100을 소수 첫째 자리로 쓴다(점검 기준은 끝 0 제거: `15%`). 금지 표현(적정가 확정 등)을 쓰지 않는다. 문구는 모두 임시다(`JudgementLabels`).

| key(label) | code → label | basis |
|---|---|---|
| `category`("카테고리 대비 반응") | `higher` "높음" | 이 상품 전환율 37.5%의 95% 구간(32.9~42.3%) 하한이 같은 카테고리 기존 상품 평균(20.0%)보다 높습니다. |
| | `lower` "낮음" | …구간(…) 상한이 같은 카테고리 기존 상품 평균(60.0%)보다 낮습니다. |
| | `similar` "비슷" | …구간(…)이 같은 카테고리 기존 상품 평균(35.0%)과 겹쳐 높고 낮음을 판정하지 않습니다. |
| | `insufficient` "판정 보류" | 이 상품의 고유 조회자가 30명 미만이라 판정하지 않습니다. / 같은 카테고리 기존 상품의 고유 조회자가 30명 미만이라 판정하지 않습니다. / 같은 세부 카테고리의 기존 상품 평균을 낼 수 없어 판정하지 않습니다. (이 상품 소표본 → 기존 소표본 → 비교 없음 순) |
| `price`("가격 검토 방향") | `check_price` "가격 먼저 점검" | 카테고리 대비 반응이 낮고, 카테고리 중앙값 대비 가격 차이 16.3%가 점검 기준 15% 이상이라 가격을 먼저 점검해 볼 수 있습니다. |
| | `no_signal` "점검 신호 없음" | 카테고리 대비 반응은 낮지만 카테고리 중앙값 대비 가격 차이 11.8%가 점검 기준 15% 미만입니다. / 카테고리 대비 반응이 낮지 않아 가격 점검 신호가 없습니다. |
| | `insufficient` "판정 보류" | 카테고리 대비 반응을 판정하지 않아 가격 방향도 판정하지 않습니다. / 카테고리 가격 위치를 낼 수 없어 판정하지 않습니다. |

`pricePosition`이 `null`이면 category가 `higher`·`similar`여도 price는 `insufficient`다(사용자 결정 3 그대로: 가격 위치가 없으면 "신호 없음"이라고도 말할 수 없다).

### AI 입력 (`AiInsightInputMapper`, `InsightMetricNames`)
- `같은 카테고리 기존 상품 평균 가상 구매 전환율(%)` = `categoryBaseline.conversionRate` × 100(다시 반올림하지 않는다, `0.103` → `10.3`).
- `기존 상품 대비 상대 반응(배)` = `categoryBaseline.ratio` **그대로**(× 100 하지 않는다). 응답 `ratio`가 이미 소수 둘째 자리 HALF_UP이라 ai 값 규칙(배수 소수 둘째 자리, ADR-037 `times`)을 만족하고 다시 반올림하지 않는다.
- `categoryBaseline`이 `null`이면 두 키 모두 없고, 기존 평균이 없으면(`conversionRate` `null`) 둘 다, `ratio`만 `null`이면 `ratio` 키만 뺀다(`null`·`0`은 넣지 않는다).
- 테스트 상품 평균·카테고리 이름·기존 조회자 수는 ai 명세에 없어 넣지 않는다. 판정 카드는 `proposed.judgements`를 그대로 넣으므로 5장이 들어간다. ai 쪽은 카드가 없으면 "그 항목을 판정하지 않은 것"으로 읽으니 코드 변경 없이 받는다(ai 명세 6절).

### 설정과 기동 검사
| 설정 | 기본값 | 잘못된 값 |
|---|---|---|
| `rocket.dashboard.price-check-diff-rate` | 0.15 | 0 미만이거나 없으면 기동 실패(0은 허용: 중앙값과 같거나 비싼 상품이 모두 점검 대상) |

ADR-029 제안값이라 코드에 상수로 두지 않는다. 소표본 30명은 기존 `small-sample-viewers`를 그대로 쓴다.

### ratio를 둘째 자리로 한 이유
메인 에이전트의 처음 제안은 `ratio`도 `ConversionRate`와 같은 소수 셋째 자리였다. 둘째 자리로 바꿨다.
- ai 값 규칙이 배수를 소수 둘째 자리 HALF_UP으로 정했다. AI 입력이 응답 `ratio`를 그대로 쓰므로(× 100 안 함) 응답이 셋째 자리면 AI 쪽에서 다시 반올림해야 하고, 이중 반올림이 생긴다(정확한 값 1.2349는 1.23인데 먼저 1.235로 반올림하면 1.24가 된다. `CategoryBaselineRuleTests`가 이 값을 확인한다).
- frontend 목(`dashboardMocks.ts`)도 `ratio`를 둘째 자리로 반올림하고 `formatRatioTimes`로 보인다.

### 쿼리와 응답 시간
- 지표 SQL은 최대 8개다: ROC-138 후속(직전 칸 core)까지 최대 7개였고 카테고리 비교 1개가 더해졌다(세부 카테고리 상품이고 고른 기간이 운영 기간과 겹칠 때, 이 상품 데이터가 없어도 부른다). 카테고리 조회는 가격 위치와 같이 한 번만 읽는다(중량이 없어도 카테고리가 있으면 읽는다). (2026-11-12 ROC-317: 가격 평가 분포 SQL 1개가 더해져 최대 9개다, [`2026-11-12-price-survey.md`](2026-11-12-price-survey.md).)
- **측정 (2026-11-04, 새 SQL만)**: 측정 스크립트는 저장소에 없다(judgements ADR "응답 시간 측정"과 같은 이유). 임시 `postgres:17` 컨테이너(개발 PC Docker, 기본 설정)에 `product`·`behaviorEvent` 표와 V1 인덱스만 만들고(외래 키·다른 컬럼 없는 단순화), `generate_series`로 넣고 `analyze`한 뒤 캐시가 찬 상태에서 `EXPLAIN (ANALYZE, BUFFERS)`로 세 번 쟀다.
  - 데이터: `behaviorEvent` 667,500행. 대상 상품(세부 카테고리 100) `impression` 50,000행(고유 20,000명)·`product_view` 5,000행(고유 4,000명)·`virtual_purchase` 1,000행. 같은 카테고리 기존 상품 300개(그중 25개는 10,000행씩: impression 80%·product_view 15%·cart_add 5%, 나머지 275개는 product_view 60행·virtual_purchase 8행), 다른 기업 테스트 상품 5개(product_view 500행·virtual_purchase 60행), 다른 세부 카테고리 20개에 기존 상품 300개씩(6,000개, 무작위 view 30행씩). 카테고리 100의 `product_view` 61,500행·`virtual_purchase` 3,500행(`impression`·`cart_add`는 이 SQL이 읽지 않는다).
  - 결과: 실행 시간 78.6 / 82.1 / 77.5 ms. 계획은 `behaviorEvent_categoryId_eventType_occurredAt_idx` Bitmap Index Scan 1곳(읽은 행 65,000, 공유 버퍼 1,646)과 `product_categoryId_status_idx` Bitmap Index Scan 1곳을 쓰고 `Seq Scan`이 없다. 후보 상품(305개)을 해시로 만들어 이벤트와 해시 조인한 뒤 `count(distinct)`를 위해 정렬한다. 이 정렬(59,000행)이 기본 `work_mem` 4MB를 넘어 디스크 병합(3,752kB)을 쓴다. 대부분의 시간이 이 정렬이다.
  - API 전체는 다시 재지 않았다. 다른 지표 SQL(core 21~22 ms, 나머지 한 자릿수 ms)에 이 약 80ms가 더해져도 3초(NFR-010)보다 훨씬 짧다고 본다(추정). 카테고리의 비교 상품 이벤트가 수십만 행으로 늘면 이 SQL이 먼저 느려진다(정렬이 커진다). cold 측정과 운영 DB 사양 측정은 하지 않았다.

### 남은 위험 (고치지 않음)
- **차분 공격(ADR-049 미정)**: 다른 기업 테스트 상품이 내려가면 기간 사이에 평균이 바뀌므로, 같은 기간을 두 번 조회한 기업이 평균 차이로 내려간 상품의 값을 역산할 수 있다. 이번에 막지 않았다(대상 상품은 계산 시점 `listed`만이라 구조상 생긴다). 막으려면 대상 상품 집합을 고정하거나 최소 상품 수 기준을 두어야 한다.
- 기존 상품에는 최소 상품 수 기준이 없어 비교 상품이 한두 개뿐이면 평균이 그 상품의 값이 된다(기존 상품은 기업 자산이 아니라 개인정보 문제는 아니다). 판정은 Σ조회자 30명 기준으로만 보류한다.
- 상품별로 센 합이라 같은 소비자가 여러 비교 상품을 봤으면 여러 번 센다(ADR-049의 정의).
- 대상 상품이 "계산 시점 `listed`"라서 과거 기간의 값이 조회 시점마다 달라질 수 있다(저장하지 않는다).
- 테스트 상품 평균은 한 기업이 상품을 여럿 가질 수 있어 "다른 기업 2곳"이 상품 수와 다르다. 상품 개수는 응답에 없다.

## 고려한 대안
- 최상위 `comparison`(API 명세서 §10): 사용자 결정 1·ADR-049대로 쓰지 않았다. frontend 타입은 `proposed.categoryBaseline`을 읽는다.
- 상품 개수(N개)를 응답에 넣음: 사용자 결정 1로 넣지 않았다. 기업 수·상품 수는 비교 상품을 짐작하게 한다.
- 기업 수를 이벤트가 있는 모든 테스트 상품 기업으로 셈: 조회자 0명인 기업의 구매자만 합에 기여해 평균이 한 기업의 값이 될 수 있어 조회자 기준으로 셌다(위 「다른 기업 2곳 판정」).
- 이벤트의 `categoryId`로만 비교 상품을 정함: 내린 상품·타입·기업을 걸러야 해서 `product`와 조인이 필요하고, 상품 행의 카테고리를 기준으로 하는 쪽이 의미가 분명하다.
- `price` 카드를 "가격 평가"(비싸다 응답 40%)로 판정: ADR-029가 미정이고 사용자 결정 3으로 쓰지 않았다.
- 응답 `diffRate`(반올림 값)로 15%를 비교: 응답이 0.15여도 정확한 값이 15% 미만일 수 있어 반올림 전 분수로 비교했다(`PriceReading`).
- `ratio`를 셋째 자리로: 위 「ratio를 둘째 자리로 한 이유」.
- 카테고리 비교 SQL을 상품별로 여러 번 부름·행을 앱으로 읽음: 대시보드 3초(NFR-010)와 CLAUDE.md의 "DB에서 센다" 규칙에 맞게 SQL 하나로 합산까지 했다.

## 영향
- 바뀌는 것: `ProductMetricsResponse`(`Proposed.categoryBaseline`, `CategoryBaseline`, `TestProductsBaseline`, 판정 카드 5장), `ProductMetricsQuery`(`CATEGORY_BASELINE_SQL`, `countCategoryBaseline`, `CategoryBaselineCounts`), `ProductMetricsService`(카테고리 한 번 읽기, 비교 SQL 호출, `PriceReading`), `ProposedMetricsBuilder`(생성자에 `priceCheckDiffRate` 추가, `build` 인자 `CategoryComparison`·`PriceReading`), 새 `CategoryBaselineRule`·`PriceCheckRule`·`PriceReading`·`CategoryComparison`, `PricePositionCalculator`(반환 `PriceReading`), `JudgementLabels`, `ConversionRate.times`, `AiInsightInputMapper`·`InsightMetricNames`(지표 2개), `application.properties`(설정 1개), 테스트, README.
- 바꾸지 않은 것: 기존 응답 필드의 값·순서(새 필드와 카드 추가만), 확인 순서·오류 코드, 마이그레이션, `.feature` 파일, 데이터 없음 판단.
- frontend: `proposed.categoryBaseline`을 읽으면 "기존 평균 대비" 카드와 판정 표시를 그릴 수 있다. 판정 카드는 5장이 되고 순서가 `sample`·`category`·`trend`·`target`·`price`다(인덱스가 아니라 `key`로 찾아야 한다). frontend 타입과 다른 점은 아래 「확인 필요」.
- AI: 입력 지표 2개와 판정 카드 `category`·`price`가 더해진다. 이름·값 규칙은 ai 명세 4·5·6절 그대로라 ai 코드 변경은 필요 없다. 프롬프트 예시·평가 사례(ROC-91)는 ai가 고친다.
- 접수 요청 한 번에 지표 SQL이 대시보드 조회와 같은 수만큼 돈다(`unit=week`이면 카테고리 비교 SQL 1개가 더해진다).
- 수정해야 할 문서: 백엔드 API 명세서 §10(`proposed.categoryBaseline`, 판정 카드 category·price, `comparison` 안 쓴다는 점), 공통 ADR-049·029(필드 이름·판정 코드·반올림·`ratio` 자릿수), 지표 정의 문서. 저장소 문서는 이 ADR, [`2026-11-03-dashboard-judgements.md`](2026-11-03-dashboard-judgements.md)(일부 대체 표시), [`2026-11-04-insight-input.md`](2026-11-04-insight-input.md), [`2026-10-29-confluence-spec-gaps.md`](2026-10-29-confluence-spec-gaps.md), README를 고쳤다. Confluence는 건드리지 않았다.
- 후속 작업: QA가 카테고리 비교·가격 검토 TC 시나리오를 추가하면 연결 코드를 쓴다(지금은 `.feature`에 없다: `TC 시나리오 없음`). 차분 공격 대응과 기존 상품 최소 수 기준은 정해지면 더한다.

## 확인 필요
- **frontend 타입과 다른 점**: (1) `categoryBaseline.conversionRate`가 `null`일 수 있다(타입은 `Ratio`). `readCategoryBaseline`이 숫자가 아니면 블록 전체를 버려 기존 평균이 없을 때 "기존 평균 대비" 카드가 안 그려진다(의도에 맞을 수 있지만 확인 필요). `ratio`도 `null`일 수 있고 같은 이유로 블록이 버려진다. (2) `uniqueViewers`·`smallSample`·`testProducts`는 타입에 없다(화면이 쓰려면 타입을 더해야 한다). (3) `ratio`는 소수 둘째 자리다. (4) 판정은 서버가 정한다: 윌슨 구간 기준이고 `lower`·`insufficient`의 tone은 `caution`·`neutral`이다. frontend 목(`dashboardMocks.ts`의 `judgementForRatio`)은 `ratio` ≥ 1.2·≤ 0.8로 정하고 낮음·판정 보류 tone을 `negative`로 쓰므로 실제 응답과 다르다(목일 뿐이다).
- **공통 ADR-049 미정 항목**: 비교 상품 카테고리를 `product.categoryId`로 정한 것, 상위 카테고리 보정(ADR-023)을 쓰지 않는 것, 기존 상품 최소 상품 수 기준이 없는 것, 다른 기업 2곳을 조회자 기준으로 센 것, 차분 공격을 막지 않은 것을 ADR-049에 반영할지.
- 판정 문구 전부(임시, `JudgementLabels`). 특히 "가격 먼저 점검"·"점검 신호 없음" 문구와 basis 문장.
- 가격 점검 기준 15%와 소표본 30명은 ADR-029 제안값이다. 확정되면 설정 기본값과 지표 정의 문서를 고친다.
- 가격 위치가 없을 때(중량 없음·표본 부족) category가 `higher`·`similar`여도 `price`가 `insufficient`인 것이 맞는지(사용자 결정 3의 문장 그대로 구현했다).
- **`testProducts.conversionRate`가 1을 넘을 수 있다**: 조회자 없이 구매만 있는 기업의 구매자도 `testBuyers` 합에 들어가고(기업 수에만 세지 않는다), core `uniqueBuyers`와 같은 방침(조회 없는 구매도 센다)이라 Σ구매자 > Σ조회자가 될 수 있다. 기존 상품 평균도 같다(1을 넘을 수 있음). 화면이 0~1을 가정하면 안 된다. 이 방침을 유지할지(조회자가 있는 상품의 구매자만 셀지)는 ADR-049와 함께 확인한다.
- **카드 `basis` 숫자와 판정의 반올림 차이**: `basis`는 응답에 있는 반올림 값(소수 첫째 자리 %)을 쓰고 판정은 반올림 전 값으로 한다. 그래서 화면 숫자만 보면 같거나 거꾸로 보일 수 있다(예: 구간 하한이 15.04%이고 기존 평균이 15.0%이면 "하한 15.0%가 평균 15.0%보다 높습니다"라고 나온다. 반대로 반올림 값은 달라 보여도 경계에서 "비슷"일 수 있다). 문구는 임시라 이번에는 바꾸지 않았고, 값을 더 길게 보이거나 "반올림 전 값 기준"이라고 덧붙일지는 문구 확정 때 정한다.
- 데이터 없음(이 상품 조회·구매 0건)일 때도 카테고리 비교를 내는 것이 맞는지. 현재는 기존 평균을 참고로 낸다.
- `ratio`가 1을 넘는 이유가 이 상품 전환율에 조회 없는 구매자가 섞인 경우일 수 있다(core `uniqueBuyers`의 정의, 지표 정의 2절).
