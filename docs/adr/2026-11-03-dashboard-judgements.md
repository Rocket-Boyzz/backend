# 상품 지표의 서버 판정 묶음 proposed: 윌슨 구간·표본 단계·핵심 타깃·기간 추이·판정 카드·수집 점검

- 상태: 확정 (저장소 결정. 공통 ADR-029·040은 아직 제안이고, 두 ADR이 정하지 않은 필드 이름·`code` 추가·문구(임시)·임시 규칙·기준값 설정은 이 ADR에서 정했다). 일부 대체됨(→ [2026-11-12-price-survey.md](2026-11-12-price-survey.md)): `proposed.priceSurvey`(가격 평가 분포)
- 날짜: 2026-11-03 (2026-11-04 ROC-199: 카테고리 비교 `categoryBaseline`과 판정 카드 `category`·`price`를 더해 아래 「범위와 위치」·「판정 카드」·「설정과 기동 검사」·「쿼리와 응답 시간」·「영향」 일부를 대체했다. 새 규칙은 [`2026-11-04-dashboard-category-baseline.md`](2026-11-04-dashboard-category-baseline.md))
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-138(선행 ROC-134~137)·ROC-123(가격 통계)·ROC-159(가격 위치 산식, 댓글 2026-11-02)·ROC-180(전체 중량), 공통 ADR-029(ADR 2026-10-30, 제안: 서버 판정 규칙)·ADR-040(ADR 2026-11-03, 제안: `proposed` 묶음·판정 형식)·ADR-037(판정 카드 key)·ADR-039(소표본 판정은 고른 기간 기준), 지표 정의 ROC-157(ai PR #57 초안) 2.3·3.4절, ai PR #60 `docs/data/category-price-stat.md` 4절, 공통 ADR-035(제안), [`2026-11-03-category-price-stats.md`](2026-11-03-category-price-stats.md), frontend `design/ROC-57` `src/pages/dashboard/dashboardTypes.ts`의 `ProposedDashboardMetrics`, [`2026-11-02-dashboard-core-metrics.md`](2026-11-02-dashboard-core-metrics.md), [`2026-11-02-dashboard-trend.md`](2026-11-02-dashboard-trend.md), [`2026-11-02-dashboard-segments.md`](2026-11-02-dashboard-segments.md), [`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md)

## 배경
ROC-138(대시보드·AI용 집계 API) 중 "서버 판정 계산"을 구현해야 했다. 판정 값은 서버가 계산한다(CLAUDE.md, AIR-009: AI에 계산을 맡기지 않는다).
판정 규칙의 근거는 공통 ADR-029(제안)뿐이다. 요구사항·MVP 문서에는 판정 기준값·문구 근거가 없다. ADR-029가 정한 것:
- 표본 충분도: 고유 조회자 30명 미만 판정 보류, 30명 이상 100명 미만 예비, 100명 이상 판정 가능.
- 기간 추이: 첫 주와 마지막 주의 95% 구간이 겹치지 않으면 상승 또는 하락.
- 핵심 타깃: 고객군 조회자 30명 이상, 상대 반응(고객군 전환율 ÷ 전체 전환율) 1.2배 이상, 구간 하한 > 전체 전환율이면 후보.
- 수집 점검: 조회 없는 구매 비율(기간 안 `product_view` 없이 구매한 고유 소비자 ÷ 고유 구매자) 10% 초과면 점검.
- 전환율에 윌슨 95% 구간. KPI 노출 대비 조회율(참고 지표, FR-047 Should). ADR-029의 처음 정의는 고유 조회자 ÷ 고유 노출자였고, 2026-11-04부터 노출·조회가 모두 있는 소비자 ÷ 고유 노출자(0~1, 노출 0이면 impression null)다(아래 "노출" 절, ai#57 2.4절).
- 30·100·1.2·10%는 시안 제안값이다.

공통 ADR-040(제안)은 판정 값을 metrics 응답의 `proposed` 묶음 아래 frontend 제안 이름으로 두고(모두 선택 필드), 공통 판정 형식을 `judgement = { tone: 'positive'|'neutral'|'caution'|'negative', label }`, 판정 카드를 `judgements[].{ key, label, judgement, basis }`(key는 sample·category·trend·target·price, ADR-037)로 제안했다.
지표 정의 초안 3.4절은 추이 칸을 끝나지 않은 칸도 "모든 칸을 그대로 쓴다"(서버 판정의 첫 주·마지막 주 비교 포함)고 했고, 2.3절은 조회 없는 구매 비율을 "대시보드 화면에는 내지 않는다"고 했다.

## 결정

### 범위와 위치 (사용자 결정 1·2)
- 넣는 것: 윌슨 95% 구간(상품 전체·추이 칸·고객군), 표본 충분도, 핵심 타깃 후보, 기간 추이 판정, 직전 칸 값, 노출과 노출 대비 조회율, 가격 위치(아래 절, ROC-123 병합 뒤 사용자 승인으로 더함), 판정 카드(처음 3장 sample·trend·target, 2026-11-04부터 5장), 수집 점검(로그만), 카테고리 비교 `categoryBaseline`(2026-11-04 ROC-199), 고객군 전체 대비 배수 `segmentRatios`·핵심 타깃 1·2위 차이 `keyTargetGap`(2026-11-09 ROC-212).
- 넣지 않는 것: 가격 평가("비싸다" 응답 비율), 한 줄 요약 `summary[]`. ~~카테고리 대비 `categoryBaseline`(ROC-161)과 판정 카드 key `category`·`price`~~는 2026-11-04(ROC-199)에 더했다(대체: [`2026-11-04-dashboard-category-baseline.md`](2026-11-04-dashboard-category-baseline.md)). 처음에는 price 카드 "가격 검토 방향"이 "반응 낮음" = 카테고리 대비를 필요로 하는데 ROC-161이 정해지지 않아 빼 두었다.
- 응답 `ProductMetricsResponse`의 마지막 필드 `proposed`(record `Proposed`)에 둔다. **늘 객체**이고, 계산할 수 없는 값은 `null`, 배열은 빈 배열이다. 기존 필드·순서·데이터 없음 모양은 바꾸지 않았다.
- 필드 이름은 frontend `ProposedDashboardMetrics`를 따른다: `conversionInterval`, `previous`, `impression`, `pricePosition`, `categoryBaseline`(2026-11-04), `sample`, `trendIntervals`, `segmentIntervals`, `segmentRatios`(2026-11-09 ROC-212), `keyTargetGroups`, `keyTargetGap`(2026-11-09 ROC-212), `judgements`(마지막은 frontend 타입에 없고 ADR-040의 판정 카드다).

### 공통 규칙
- 비율·구간 값은 모두 0~1이고(`pricePosition.diffRate`는 음수·1 초과 가능) `conversionRate`와 같은 반올림이다: 소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거, 지수 표기 없음(`ConversionRate.rounded`).
- **판정 비교는 반올림 전 값으로 한다.** 응답에 낸 반올림 값으로 다시 비교하지 않는다(예: 구간 하한 0.3004와 전체 전환율 0.3은 응답에서 둘 다 0.3이지만 하한이 높다고 본다).
- 판정 형식 `judgement`는 frontend 형식(`tone`·`label`)에 코드 값 `code`를 더한 `{ code, tone, label }`이다(사용자 결정 3). 화면은 `code`로 분기하고 `label`을 그대로 보일 수 있다.
- 문구는 모두 **임시**다(사용자 결정 3). `dashboard/service/JudgementLabels` 한 곳에 모았다. 문장의 기준 숫자(30·100명, 1.2배)는 설정값에서 만든다. **`basis`에는 응답 `metrics`에 있는 값과 설정 기준값만 쓰고, 날짜는 `YYYY-MM-DD`로 쓴다**(ai PR #67 `docs/api/insight-input.md` 6절: AI 수치 검사가 근거 문장의 숫자를 응답 값과 맞춰 보고 `10-19`를 숫자 둘로 읽는다). 그래서 날 수(`days`)·"30~99명"처럼 계산한 범위 끝(100 − 1)·후보 개수를 `basis`에 넣지 않는다(후보 개수는 `label`에만 있다). 퍼센트는 반올림한 0~1 값 × 100을 소수 첫째 자리로 쓴다(응답 값은 소수 셋째 자리까지라 다시 반올림되지 않는다: 0.181 → 18.1%. 더 긴 값이 들어와도 예외 없이 HALF_UP 한 번). 금지 표현(적정가 확정·구매력 단정·출시 성공 보장·실제 매출)을 쓰지 않는다.

### 윌슨 95% 구간 (`WilsonInterval`)
- z = 1.96. p = x ÷ n, 중심 = (p + z²/2n) ÷ (1 + z²/n), 반폭 = z·√(p(1−p)/n + z²/4n²) ÷ (1 + z²/n), [0, 1]로 자른다.
- n = 고유 조회자, x = 구매자(상품 전체·고객군은 `uniqueBuyers`, 추이 칸은 전환한 조회자 = 칸의 `uniqueBuyers`). n = 0이면 구간이 없다.
- 검증값: 3/10 → 0.108~0.603, 60/200 → 0.241~0.367, 30/120 → 0.181~0.334, 70/150 → 0.389~0.546.
- `conversionInterval: { lower, upper }`: 상품 전체. 고유 조회자 0명이면 `null`.
- `trendIntervals: [{ period, lower, upper }]`: 응답 `trend`(요청 `unit`)의 칸마다, 같은 순서·개수. 조회자 0명 칸은 `lower`·`upper` `null`. `trend`가 비면 빈 배열.
- `segmentIntervals: [{ group, lower, upper }]`: 연령대 5칸 다음 성별 2칸(연령대×성별 제외, frontend 주석 "연령대·성별 고객군"). 0명 칸은 `null`. `segments`가 비면 빈 배열.

### 표본 충분도 (`sample`, `SampleStageRule`)
- 상품 전체 `core.uniqueViewers`(고른 기간 기준, ADR-039)로 판정한다.
- 소표본 기준(설정 `rocket.dashboard.small-sample-viewers`, 30) 미만 `insufficient`/caution/"판정 보류", 그 이상 판정 가능 기준(새 설정 `rocket.dashboard.judgeable-viewers`, 100) 미만 `preliminary`/neutral/"예비", 그 이상 `judgeable`/positive/"판정 가능". 정확히 30명은 예비, 정확히 100명은 판정 가능.
- 30명은 따로 두지 않고 `SmallSampleRule`을 그대로 쓴다(`smallSample`과 어긋나지 않게).
- `sample = { judgement, label, shortLabel }`. `label`은 "표본 판정 가능 (100명 이상)", "표본 예비 (30명 이상 100명 미만)", "표본 판정 보류 (30명 미만)"(숫자는 설정에서). `shortLabel` = `judgement.label`.

### 핵심 타깃 후보 (`keyTargetGroups`, `KeyTargetRule`)
- 연령대·성별·연령대×성별 모든 칸 중 (a) 소표본 아님(30명 이상) (b) 칸 전환율 ÷ 전체 전환율 ≥ 새 설정 `rocket.dashboard.key-target-lift`(1.2) (c) 칸 윌슨 하한 > 전체 전환율을 모두 채운 칸의 `group`.
- (b)는 고유 수를 그대로 곱해 비교한다(칸 구매자 × 전체 조회자 ≥ 배수 × 칸 조회자 × 전체 구매자). 정확히 1.2배인 경계에서 부동소수 오차가 나지 않는다. (c)는 반올림 전 하한과 전체 구매자 ÷ 전체 조회자를 비교한다.
- 전체 전환율이 `null`(조회자 0명)이거나 0이면 후보가 없다. 상품 전체가 소표본이면 후보를 비운다(고른 기간 기준으로 고객군 결론을 내지 않는다, ADR-039).
- ~~순서는 응답 `segments` 순서(연령대 → 성별 → 연령대×성별).~~ 2026-11-09(ROC-212)부터 **전환율(소수 셋째 자리로 보이는 값) 높은 순**이고 같으면 연령대 → 성별 → 연령대×성별 순서다. 후보 판정(a~c)은 그대로이고 순서만 바뀐다. 1·2위 차이 `keyTargetGap`·전체 대비 배수 `segmentRatios`와 설정 `key-target-close-gap`은 [`2026-11-09-key-target-comparison.md`](2026-11-09-key-target-comparison.md). 없으면 빈 배열.

### 직전 칸 (`previous`)
- 응답 `trend`(요청 `unit`)의 끝에서 두 번째 칸: 주 단위는 직전 주, 일 단위는 전날. `{ conversionRate, uniqueBuyers, uniqueViewers, viewRate }`는 그 칸 값 그대로이고, `uniqueBuyers`는 추이 칸의 뜻(전환한 조회자)이다. 칸이 2개 미만이면 `null`.
- **`viewRate`는 그 칸의 노출 대비 조회율이다**(2026-11-04 변경. 근거: frontend 요청 "노출 대비 조회율 카드의 '직전 주 대비' 줄이 `previous.viewRate`가 늘 `null`이라 빠진다". 화면은 기간 전체 `impression.viewRate`와 `previous.viewRate`의 차이를 그린다). 처음(2026-11-03)에는 칸별 노출 집계가 없어 늘 `null`이었다.
  - 칸의 범위 R' = 응답 `trend`의 그 칸이 센 실제 날짜 범위다(`TrendCells.cellRange`: 칸 이름(일 단위 그 날짜, 주 단위 월요일)부터 칸 끝까지를 고른 기간 R로 자른 것). 일 단위는 전날 하루, 주 단위는 직전 주 월~일이고, 고른 기간 시작에 잘린 첫 주면 잘린 범위(예: R이 10-28 시작이면 10-28~11-01)다. 직전 칸은 늘 마지막 칸이 아니라 끝은 잘리지 않지만, 함수는 양쪽을 모두 자른다.
  - 값은 `impression.viewRate`와 **같은 정의**다: R' 안에 그 상품의 `impression`과 `product_view`가 모두 있는 서로 다른 `consumerId` 수 ÷ R' 안 고유 노출자(`impression`이 있는 서로 다른 `consumerId`). 0~1, 반올림은 `ConversionRate`(소수 셋째 자리 HALF_UP 한 번, 끝 0 제거). R' 밖의 노출·조회는 세지 않는다. 노출 없이 조회만 한 소비자는 분자·분모에서 빠진다. 노출은 R' 안인데 조회가 R' 밖(예: 다음 날)이면 분모에만 센다.
  - 그 칸의 고유 노출자가 0명이면 `previous.viewRate`만 `null`이고 다른 `previous` 필드는 그대로다. 노출만 있고 조회가 없으면 `0`이다. 칸이 2개 미만이라 `previous` 자체가 `null`이면 그대로다(SQL도 부르지 않는다).
  - 세는 방법: 새 SQL이 아니라 기존 core SQL(`ProductMetricsQuery.countCore`, `uniqueImpressed`·`impressedViewers`)을 R' 범위로 한 번 더 부른다. 식은 `ProposedMetricsBuilder.viewRate` 한 곳에 있고 `impression`과 `previous`가 같이 쓴다(식을 두 곳에 만들지 않는다). 부르는 곳은 `ProductMetricsService.previousCellCounts`이고, 추이 칸이 2개 이상일 때만 부른다. core 값을 한 번 더 세지만 `previous`의 다른 값(`conversionRate`·`uniqueBuyers`·`uniqueViewers`)은 `trend` 칸 그대로라 바뀌지 않는다. `trend[]`에는 `viewRate`를 더하지 않는다(`trend` 모양 그대로).

### 노출 (`impression`)
- 근거: ai PR #57 `docs/metrics/dashboard-metrics.md` 2.4절(ROC-157)에 맞춰 변경, 2026-11-04. #115 댓글의 요청이다. 처음(2026-11-03)에는 `{ uniqueViewers, viewRate }`, viewRate = `core.uniqueViewers` ÷ 고유 노출자(1 초과 허용)였다.
- 모양 `{ uniqueImpressed, viewRate }`. **`impression.uniqueImpressed`는 고유 노출자** = 기간 R 안에 그 상품의 `impression`이 있는 서로 다른 `consumerId` 수. 이름을 `uniqueViewers`에서 바꿨다(`core.uniqueViewers`(상세 조회자)와 헷갈리지 않는다).
- `viewRate` = R 안에 그 상품의 `impression`과 `product_view`가 **모두** 있는 서로 다른 `consumerId` 수 ÷ 고유 노출자. 노출 없이 조회만 한 소비자는 분자에서 빠지므로 **항상 0~1**이다(1 초과 없음). 노출·조회의 순서는 보지 않는다. 노출은 있는데 조회가 기간 밖이면 분자에서 뺀다. 반올림은 전환율과 같다(`ConversionRate`, 소수 셋째 자리 HALF_UP, 끝 0 제거). 노출만 있고 조회가 없으면(데이터 없음) `uniqueImpressed` N·`viewRate` 0이다.
- **고유 노출자가 0명이면 `proposed.impression` 자체가 `null`**이다(키는 응답에 남는다). 운영 기간과 겹치지 않을 때도 `null`이다.
- 그대로: 추이·고객군에는 넣지 않는다(`previous.viewRate`만 직전 칸 범위로 따로 센다, 2026-11-04 변경. 위 직전 칸 절), 노출 소표본 기준은 없다, 데이터 없음 판단 `hasEvents()`는 조회·구매만 본다, `core`·`trend`·`segments` 값은 변하지 않는다.
- 세는 방법: core SQL을 `consumerId`별로 한 번 묶은 뒤(안쪽 `group by "consumerId"`, 종류별 행 수는 `count(*) filter`) 바깥에서 조회·구매 행 수(합)·고유 조회자·고유 구매자·고유 노출자(`CoreCounts.uniqueImpressed`)·노출과 조회가 모두 있는 소비자(`CoreCounts.impressedViewers`)를 센다. 안쪽 `where`는 상품 같음·종류 목록·발생 시각 범위 그대로라 V1 인덱스를 계속 탄다(`ProductMetricsQueryTests`). 한 소비자의 조회·구매 행 수 합이 기존 `count(*)`와 같아 `core` 값은 같다.

### 기간 추이 판정 (`TrendJudgement`, 사용자 결정 4)
- 요청 `unit`과 관계없이 **늘 주 칸**(월요일 시작, Asia/Seoul)으로 판정한다. `unit=week`면 이미 센 `trend`를 쓰고, `unit=day`면 데이터가 있을 때만 같은 기간으로 추이 SQL을 주 단위로 한 번 더 부른다.
- 기간 경계에 일부만 걸친 주와 끝나지 않은 주도 그대로 쓴다(지표 정의 초안 3.4절).
- 순서: 주 칸 1개 이하 → `not_comparable`/neutral/"비교 불가", 첫 주·마지막 주 중 하나라도 소표본 → `insufficient`/neutral/"판정 보류", 첫 주 상한 < 마지막 주 하한 → `rising`/positive/"상승", 첫 주 하한 > 마지막 주 상한 → `falling`/caution/"하락", 그 밖 → `flat`/neutral/"변화 판정 없음"(첫 주 상한 = 마지막 주 하한처럼 맞닿으면 겹친 것으로 본다). 데이터 없음이면 `insufficient`. 가운데 주는 보지 않는다.

### 가격 위치 (`pricePosition`, `PricePositionCalculator`)
- 근거: ROC-159 Jira 댓글(조승현, 2026-11-02) "대시보드 가격 위치 = (테스트 상품 100g당 가격 − `medianPrice`) ÷ `medianPrice`", 예시 파이/케익 중앙값 1,863원, 테스트 상품 5,000원·240g(100g당 2,083원) → +11.8%. ai PR #60 `docs/data/category-price-stat.md` 4절(테스트 상품도 같은 식, 반올림해 저장한 `medianPrice`로 나누고 테스트 상품 100g당 가격은 계산 중에 반올림하지 않음, 그림: 띠 p25~p75·세로선 median·점 = 테스트 상품), 저장소 ADR `2026-11-03-category-price-stats.md`(100g(ml)당 = `price * 100.0 / totalAmount`, 표본 조건, ok/insufficient, 원 단위 정수), 공통 ADR-035·040 2-2(제안), frontend develop `dashboardTypes.ts` `pricePosition { diffRate, medianPrice, p25Price, p75Price }`.
- 응답: `pricePosition: { diffRate, medianPrice, p25Price, p75Price, unitPrice, amountUnit }`.
  - `diffRate` = (테스트 상품 100g(ml)당 가격(반올림 전) − `medianPrice`) ÷ `medianPrice`. 정확한 분수 (price × 100 − median × totalAmount) ÷ (median × totalAmount)를 `conversionRate`와 같은 모양(소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거)으로 반올림한다. 음수일 수 있다(HALF_UP이라 −0.0005 → −0.001). 예: 5,000원·240g, 중앙값 1,863 → 0.118.
  - `medianPrice`·`p25Price`·`p75Price`: ROC-123 계산 값 그대로(100g(ml)당 원 정수, 응답 이름은 ROC-123 price-stats 응답과 같다).
  - `unitPrice`: 테스트 상품 100g(ml)당 가격, 화면 표시용 원 단위 HALF_UP(2,083.33 → 2,083). diffRate 계산에는 쓰지 않는다. **이름은 제안이라 frontend와 확정이 필요하다.**
  - `amountUnit`: `g`·`ml`(카테고리 단위 = 테스트 상품 단위).
- 조회 기간·이벤트와 관계없다. 상품의 현재 가격·전체 중량(진열 중 수정 없음, BR-018)과 지금 표본으로 계산한다. 그래서 데이터 없음(조회·구매 0건)이어도, 운영 기간과 겹치지 않는 요청이어도 계산할 수 있으면 낸다.
- **통계 읽기**: 대시보드의 같은 REPEATABLE READ 읽기 전용 트랜잭션 안에서 ROC-123의 저장하지 않는 계산 `CategoryPriceStatQuery.compute(categoryId, CategoryPriceStatService.MIN_SAMPLE_COUNT)`를 부른다(public 메서드·상수라 ROC-123 코드를 고치지 않았다). 저장할 수 있는 `CategoryPriceStatService.get()`은 부르지 않는다. 이유: 대시보드 트랜잭션은 읽기 전용이고, 대시보드 조회마다 `categoryPriceStat` 행이 생기면 안 되며, 같은 SQL을 대시보드에 복사하면 산식이 두 곳에 생긴다. 그래서 응답 값은 price-stats API와 같은 표본·산식이지만 `computedAt`(저장 시각)은 없다.
- 카테고리는 `CategoryRepository.findById`로 읽는다(세부 카테고리 여부·단위). 테스트 상품에 중량이 없으면 카테고리도 읽지 않는다.
- **`null`인 경우**(키는 둔다. 이유는 응답·로그에 넣지 않는다):

| 경우 | 통계 계산 |
|---|---|
| 테스트 상품 `totalAmount`·`amountUnit`이 NULL(V8 전 승인 상품) | 하지 않음(카테고리도 읽지 않음) |
| 카테고리가 없거나 세부 카테고리(depth 3)가 아님 | 하지 않음 |
| 테스트 상품 단위 ≠ 카테고리 단위 | 하지 않음 |
| 카테고리 통계가 `insufficient`(표본 5개 미만) | 함 |
| 통계가 `ok`인데 `medianPrice`가 없거나 0 이하, 또는 `p25Price`·`p75Price`가 없음(정상 데이터에서는 생기지 않음) | 함 |

### 판정 카드 (`judgements`)
- ~~늘 3장, 순서 `sample` → `trend` → `target`.~~ **2026-11-04(ROC-199)부터 늘 5장, 순서 `sample`("표본 충분도") → `category`("카테고리 대비 반응") → `trend`("기간 추이") → `target`("핵심 타깃") → `price`("가격 검토 방향")**. `category`·`price`의 판정과 문장은 [`2026-11-04-dashboard-category-baseline.md`](2026-11-04-dashboard-category-baseline.md)에 있다. `basis`는 서버 문장(임시). 아래 sample·trend·target 설명은 그대로다.
- sample: "고른 기간의 고유 조회자 {n}명입니다. 30명 미만은 판정 보류, 30명 이상 100명 미만은 예비, 100명 이상은 판정 가능입니다." 판정은 `sample.judgement`와 같다.
- trend: rising "첫 주(2026-10-19 주) 25.0%(18.1~33.4%)보다 마지막 주(2026-11-09 주) 46.7%(38.9~54.6%)의 전환율 95% 구간이 높습니다.", falling은 "…낮습니다.", flat은 "첫 주(…) …와 마지막 주(…) …의 전환율 95% 구간이 겹쳐 변화를 판정하지 않습니다.", insufficient "첫 주 또는 마지막 주의 고유 조회자가 30명 미만이라 판정하지 않습니다.", not_comparable "고른 기간이 한 주 안이라 비교할 주가 없습니다.", 데이터 없음 "고른 기간에 수집된 조회·구매가 없어 판정하지 않습니다.". 주 이름은 월요일 `YYYY-MM-DD`(ISO) + " 주"다. 날 수(`days`)는 문장에 쓰지 않는다.
- target: 상품 전체가 소표본이면 `insufficient`/neutral/"판정 보류" + "고른 기간의 고유 조회자가 30명 미만이라 고객군 결론을 내리지 않습니다."(ADR-039). 후보가 있으면 `candidates`/positive/"후보 {k}개" + "{그룹 목록}: 조회자 30명 이상, 전체 전환율 대비 1.2배 이상, 95% 구간 하한이 전체 전환율({x}%)보다 높습니다."(후보가 2개 이상이면 2026-11-09 ROC-212부터 끝에 " 상위 두 후보의 전환율 차이가 기준 1%p 미만이라 근소합니다." 또는 " … 기준 1%p 이상이라 차이가 있습니다."를 덧붙인다. 기준 숫자는 설정 `key-target-close-gap`에서 만든다. [`2026-11-09-key-target-comparison.md`](2026-11-09-key-target-comparison.md)), 없으면 `none`/neutral/"후보 없음" + "조회자 30명 이상, 전체 전환율 대비 1.2배 이상, 95% 구간 하한이 전체 전환율({x}%)보다 높은 고객군이 없습니다."

### 수집 점검 (사용자 결정 5)
- 데이터가 있고 `uniqueBuyers > 0`일 때, 기간 안 구매했지만 같은 기간 안 `product_view`가 없는 고유 소비자 수를 SQL 하나로 센다(`ProductMetricsQuery.countBuyersWithoutView`, 같은 REPEATABLE READ 트랜잭션, 구매·조회 모두 V1 인덱스).
- 비율이 새 설정 `rocket.dashboard.collection-check-ratio`(0.1)를 **넘으면** WARN 로그 한 줄: `수집 점검: 조회 없는 구매 비율이 기준을 넘었습니다 productId={} from={} to={} ratio={} buyersWithoutView={}`. 상품 ID·기간·비율·건수만 쓰고 소비자 ID 등 개인 단위 값은 쓰지 않는다. 정확히 10%면 남기지 않는다(고유 수를 곱해 비교).
- 응답에는 넣지 않는다(지표 정의 초안 2.3절).

### 설정과 기동 검사
| 설정 | 기본값 | 잘못된 값 |
|---|---|---|
| `rocket.dashboard.judgeable-viewers` | 100 | `small-sample-viewers` 이하면 기동 실패(예비 단계가 없어짐) |
| `rocket.dashboard.key-target-lift` | 1.2 | 1 미만이거나 없으면 기동 실패(전체보다 낮은 반응이 "상대 반응 높음"이 됨) |
| `rocket.dashboard.key-target-close-gap` | 0.01 | 0 이하이거나 1 초과이거나 없으면 기동 실패(2026-11-09 ROC-212, 1·2위 근소 판정 기준 1%p) |
| `rocket.dashboard.collection-check-ratio` | 0.1 | 0~1 밖이거나 없으면 기동 실패 |
| `rocket.dashboard.price-check-diff-rate` | 0.15 | 0 미만이거나 없으면 기동 실패(2026-11-04 ROC-199, 가격 먼저 점검 기준) |

모두 ADR-029 제안값이라 코드에 상수로 두지 않는다. 기존 `SmallSampleRule`과 같이 생성자에서 검사한다.

### 쿼리와 응답 시간
- (2026-11-04 ROC-199: 카테고리 비교 SQL 1개가 더해져 최대 8개다. 아래는 그 전 설명이다.) 지표 SQL은 최대 7개다(상품·카테고리 조회 제외): core(고유 노출자 포함), trend, 주 칸 trend(`unit=day`이고 데이터가 있을 때만), 직전 칸 core(추이 칸이 2개 이상일 때만, 2026-11-04 `previous.viewRate`), segments, 수집 점검(고유 구매자가 있을 때만), 가격 통계 계산(중량이 있고 세부 카테고리·같은 단위일 때만). 판정으로 늘어난 쿼리는 3개(+ 카테고리 조회 1개)이고 직전 칸 core가 1개 더해졌다. 모두 V1 인덱스를 탄다. 계산은 이미 센 값으로 앱에서 한다(행을 읽어 오지 않는다). 대시보드 3초(NFR-010). (2026-11-12 ROC-317: 가격 평가 분포 SQL 1개가 더해져 최대 9개다. 이 SQL은 `behaviorEvent`가 아니라 `priceRating`을 읽는다, [`2026-11-12-price-survey.md`](2026-11-12-price-survey.md).)
- 계산 로직은 Spring과 분리된 작은 클래스(`WilsonInterval`, `SampleStageRule`, `KeyTargetRule`, `TrendJudgement`, `CollectionCheckRule`, `JudgementLabels`, `PricePositionCalculator`)에 두고, `ProposedMetricsBuilder`가 묶는다.

### 응답 시간 측정 (2026-11-03, 대시보드 3초 확인. 가격 위치를 더한 뒤 다시 잼)
측정용 테스트는 커밋하지 않았다(기본 빌드에서 50만 행을 넣으면 빌드가 10초 넘게 느려지고, 태그로 빼려면 `build.gradle` 테스트 설정을 바꿔야 해서). 같은 방법으로 다시 잴 수 있게 아래에 조건을 적는다.

- 환경: Testcontainers PostgreSQL 17(`postgres:17`, 기본 설정), 개발 PC(Windows, Docker Desktop). 데이터를 넣은 뒤 `analyze`. 캐시가 찬 상태(버퍼 `shared hit`)다.
- 데이터: 4주(2026-10-12 ~ 11-08). 대상 상품(세부 카테고리, 5,000원·240g) `impression` 50,000행(고유 20,000명)·`product_view` 5,000행(고유 4,000명)·`virtual_purchase` 1,000행(고유 1,000명, 그중 150명은 조회 없음). 다른 상품 50개에 10,000행씩 500,000행(impression 80%·product_view 15%·cart_add 5%). `behaviorEvent` 전체 561,380행(같이 실행된 Cucumber 시나리오 행 포함). 소비자 30,000명. 기존 상품은 대상 세부 카테고리에 300개, 다른 세부 카테고리 20개에 300개씩(전체 6,300개, 모두 중량 있음).
- SQL별 `EXPLAIN (ANALYZE, BUFFERS)` 실행 시간(같은 실행의 두 번째, 괄호는 첫 번째). 모두 인덱스를 쓰고 `Seq Scan`이 없다. 행동 이벤트 SQL은 V1 `behaviorEvent_productId_eventType_occurredAt_idx`(Bitmap Index Scan), 가격 통계는 `product_categoryId_status_idx`와 `category_pkey`다.

| SQL | 실행 시간 | 인덱스 사용 | 읽은 행 |
|---|---|---|---|
| core(고유 노출자 포함) | 22.3 ms (22.0) | 1곳 | 56,000 |
| trend(day) | 5.8 ms (5.2) | 2곳(조회·구매) | 6,000 |
| 주 칸 trend(week) | 6.9 ms (5.7) | 2곳 | 6,000 |
| segments | 4.5 ms (5.2) | 1곳 | 6,000 |
| 수집 점검 | 2.6 ms (1.1) | 2곳(구매·조회, Hash Anti Join) | 6,000 |
| 가격 통계 계산(ROC-123 `compute`) | 0.5 ms (0.4) | 2곳(product·category) | 300 |

- metrics API 전체(MockMvc, 토큰 검증·상품·카테고리 조회·JSON 직렬화 포함, `pricePosition` 있음): `unit=day`(지표 SQL 6개) 65~93 ms, `unit=week`(5개) 58~62 ms. Docker를 막 띄운 직후의 첫 측정은 110~235 ms(SQL도 1.5~2배)로 흔들렸고, 다시 재면 위 값이다. 가격 위치를 더하기 전(56~69 ms)과 거의 같고, 3초보다 훨씬 짧다.
- **core SQL 재측정 (2026-11-04, ai#57 2.4절에 맞춰 CORE_SQL을 `consumerId`별로 묶는 쿼리로 바꾼 뒤)**: 측정용 스크립트는 저장소에 없어서(위에 적은 대로 커밋하지 않았다) 같은 조건을 새로 만들어 `psql`로 core SQL만 잰 것이다(API 전체는 다시 재지 않았다). 임시 `postgres:17` 컨테이너에 `behaviorEvent` 표와 V1 인덱스 세 개만 만들고, 위 데이터 조건을 `generate_series`로 넣었다(대상 상품 `impression` 50,000행(고유 20,000명)·`product_view` 5,000행(고유 4,000명)·`virtual_purchase` 1,000행(고유 1,000명), 다른 상품 50개 500,000행, 전체 556,150행, `analyze` 뒤, 캐시가 찬 상태). 같은 데이터에서 `EXPLAIN (ANALYZE, BUFFERS)`를 세 번씩 재서 값 비교:

| core SQL | 실행 시간(3회) | 계획 |
|---|---|---|
| 기존(`count(distinct) filter` 5개) | 30.5 / 29.2 / 30.5 ms | Bitmap Index Scan 1곳(읽은 행 56,150), 정렬(quicksort 약 4MB) |
| 새(`consumerId`별 묶음 + 바깥 집계, `impressedViewers` 포함) | 22.3 / 20.8 / 22.0 ms | Bitmap Index Scan 1곳(읽은 행 56,150), 정렬 단계 없음 |

  - 같은 데이터에서 새 쿼리가 느려지지 않았다(기존 29~31 ms, 새 21~22 ms). 새 쿼리 계획에는 `count(distinct)` 정렬 단계가 없었다(이유로 보이지만 확인하지는 않았다). 2026-11-03 측정(22.3 ms)과는 데이터가 달라(이번 데이터에서 기존 쿼리가 29~31 ms) 직접 비교하지 않고 이번 측정의 두 값끼리만 비교한다. 값은 두 쿼리가 같았다(조회 5,000·구매 1,000·고유 조회자 4,000·고유 구매자 1,000·고유 노출자 20,000, 새 쿼리의 `impressedViewers` 4,000).
  - 3초 기준(NFR-010): 새 core SQL은 약 21~22 ms이고 기존보다 빠르다. 위 API 전체 측정(65~93 ms)에서 core를 새 쿼리로 바꿔도 그 값을 넘지 않을 것으로 보지만, API 전체는 다시 재지 않았다. 3초보다 훨씬 짧다. cold 측정과 운영 DB 사양 측정은 하지 않았다(아래 남은 위험과 같다).
- **직전 칸 core (2026-11-04, `previous.viewRate`)**: 위 core SQL을 직전 칸의 하루(일 단위)·최대 7일(주 단위) 범위로 한 번 더 부른다. 식·인덱스 조건이 core와 같아 `ProductMetricsQueryTests`에 같은 `EXPLAIN` 검사를 칸 하루 범위로 하나 더 두었다(인덱스 사용, `Seq Scan` 없음). 시간은 따로 재지 않았다. 범위가 기간 전체보다 좁아 읽는 행이 적으므로 위 core(21~22 ms)보다 길지 않을 것으로 보지만, 이는 추정이고 API 전체는 다시 재지 않았다(지표 SQL 7개 직렬 실행, 3초보다 훨씬 짧을 것으로 본다).
- 해석과 남은 위험(고치지 않음):
  - core가 가장 무겁다. `impression`을 더해 읽는 행이 약 6,000에서 56,000으로 늘었고, `count(distinct)` 정렬(메모리 quicksort 약 4MB)이 대부분이었다(2026-11-04에 `consumerId`별 묶음으로 바꿔 줄었다, 위 재측정). 노출이 상품당 수십만 행으로 늘면 이 SQL이 먼저 느려진다.
  - 가격 통계 계산은 카테고리 표본 수(수백 개)에 비례해 가볍다.
  - 테스트 데이터는 상품별로 한꺼번에 넣어 한 상품의 행이 디스크에 모여 있다(core의 heap 블록 927개). 실제로는 여러 상품 이벤트가 시간순으로 섞여 들어오므로 같은 행 수라도 읽는 블록이 많고, 캐시가 비어 있으면(cold) 더 느리다. cold 측정과 운영 DB 사양 측정은 하지 않았다.

### 임시 규칙 (정해지면 고친다)
1. **x > n 자르기**: 상품 전체·고객군의 고유 구매자에는 기간 안에 조회하지 않은 구매자도 들어가 x > n일 수 있다. 윌슨 구간은 x를 n으로 잘라 계산한다(비율이 1을 넘으면 식이 성립하지 않는다). 핵심 타깃의 상대 반응(b)은 자르지 않은 고유 수로 비교한다.
2. **반올림 전 비교**: 위 공통 규칙.
3. **주 칸 판정**: `unit`과 관계없이 주 칸. 일 단위 첫날·마지막 날 비교는 하지 않는다.
4. **끝나지 않은 주 위험**: 끝나지 않은 마지막 주(예: 오늘이 수요일이면 3일 칸)는 그 주의 조회자 중 아직 7일 전환 기간이 지나지 않은 사람이 많아 전환율이 낮게 잡힌다. 그래서 실제로는 변화가 없어도 **"하락"이 나올 수 있다.** 첫 주가 일부만 걸친 주(진열일이 주 중간)여도 같은 칸을 그대로 쓴다. 초안 3.4절대로 그대로 두고, 화면은 `days`로 "일부 기간"임을 보일 수 있다.
5. **`viewRate` 범위**: 2026-11-04부터 분자가 노출과 조회가 모두 있는 소비자라 항상 0~1이다(이전에는 노출 없이 상세로 들어온 조회자 때문에 1을 넘을 수 있었다).
6. **`previous.viewRate`**: 2026-11-04부터 직전 칸의 실제 날짜 범위로 센다(위 직전 칸 절). 처음에는 칸별 노출 집계가 없어 늘 `null`이었다. 칸의 고유 노출자가 0명이면 `null`. 같은 소비자가 같은 칸 안에서 노출과 조회를 모두 했는지만 보고, 칸마다 따로 세므로 기간 전체 값과 칸 값의 차이는 칸 밖 노출·조회 때문에도 생긴다(예: 노출은 전날, 조회는 오늘이면 기간 전체에는 분자이고 오늘 칸에는 분자도 분모도 아니다).
7. **문구 전부**: `JudgementLabels`.

## 고려한 대안
- 판정 값을 응답 최상위(`sample`, `keyTargetGroups` 등)에 둠: ADR-040·사용자 결정 2대로 `proposed` 묶음에 뒀다. 이름이 확정되면 묶음만 옮기면 된다.
- 문구 없이 코드 값만: frontend 타입이 `label`을 받아 그대로 보이므로 임시 문구를 함께 냈다(사용자 결정 3).
- 기간 추이를 요청 `unit` 칸으로 판정: 일 단위면 첫날·마지막 날이 거의 늘 소표본이라 판정이 나오지 않고, ADR-029가 "첫 주와 마지막 주"로 정해 주 칸으로 했다(사용자 결정 4).
- 끝나지 않은 주를 빼고 판정: 초안 3.4절 "모든 칸을 그대로 쓴다"와 맞지 않아 고르지 않았다. 위험은 임시 규칙 4로 적었다.
- 수집 점검을 응답에 넣음: 초안 2.3절 "대시보드 화면에는 내지 않는다", 사용자 결정 5대로 로그만 남겼다.
- 핵심 타깃 비교를 `double` 나눗셈으로: 정확히 1.2배 경계에서 부동소수 오차가 날 수 있어 고유 수를 곱해 비교했다.
- 판정 기준값을 코드 상수로: 모두 제안값이라 설정으로 뒀다.

## 영향
- 바뀌는 것: `ProductMetricsResponse`(`proposed`와 `Proposed`·`Interval`·`PeriodInterval`·`GroupInterval`·`Previous`·`Impression`·`Judgement`·`Sample`·`JudgementCard`·`PricePosition`), `ProductMetricsQuery`(CORE_SQL에 `impression`·`CoreCounts.uniqueImpressed`·`impressedViewers`(2026-11-04), `countBuyersWithoutView`), `ProductMetricsService`(주 칸 추이, 판정 묶음, 수집 점검 로그, 가격 위치: `CategoryRepository`·`CategoryPriceStatQuery.compute` 호출, 직전 칸 core 한 번 더(2026-11-04 `previous.viewRate`)), `TrendCells.cellRange`(칸의 실제 날짜 범위, 2026-11-04), `ProposedMetricsBuilder.build`(직전 칸 core 값 인자 추가·`viewRate` 식을 `impression`과 공유, 2026-11-04), 새 `dashboard/service` 클래스(`WilsonInterval`, `SampleStage`, `SampleStageRule`, `KeyTargetRule`, `TrendJudgement`, `JudgementTone`, `JudgementLabels`, `CollectionCheckRule`, `ProposedMetricsBuilder`, `PricePositionCalculator`), `ConversionRate.rounded`, `SmallSampleRule.minViewers`, `application.properties`(설정 3개), 테스트, README.
- 바꾸지 않은 것: ROC-123·ROC-180 코드(읽기·호출만), 기존 응답 필드·순서·값, 데이터 없음 판단(조회·구매만), 확인 순서·오류 코드, 마이그레이션, `.feature` 파일.
- frontend: `proposed`의 값으로 카드 보조 줄·판정 카드·핵심 타깃 강조를 그린다. `proposed`는 늘 있지만 안의 값은 `null`·빈 배열일 수 있다. 2026-11-04부터 `previous.viewRate`가 채워져 `DemandDashboard.tsx`의 노출 대비 조회율 "직전 주 대비" 줄(`formatPointDelta(impression.viewRate, previous.viewRate)`)을 그릴 수 있다. 응답 모양은 그대로이고 `null`이던 값이 숫자로 온다(직전 칸의 고유 노출자가 0명이면 여전히 `null`이니 줄을 빼는 처리는 남겨 둔다).
- AI 입력(`AiInsightInputMapper`, ROC-187 [`2026-11-04-insight-input.md`](2026-11-04-insight-input.md)): `previous`는 AI 입력에 넣지 않는 값이고 매퍼가 읽지 않는다. 그래서 `previous.viewRate`가 채워져도 AI 본문은 바뀌지 않는다(`AiInsightInputMapperTests`가 `previous` 키가 없음을 본다). 판정 카드 `basis`도 `previous`를 쓰지 않는다.
- AI: 판정 값은 서버가 계산한 것이다. AI 입력에 넘길지는 ROC-138의 다른 부분(AI용 집계)에서 정한다.
- 수정해야 할 문서: 백엔드 API 명세서 §10(`proposed`), 지표 정의 문서(판정 규칙·임시 규칙), 공통 ADR-029·040(필드 이름·`code` 추가·`judgements` 위치), 공통 ADR-029·035·040의 가격 위치 "테스트 가격" 문구(판매 가격이 아니라 100g(ml)당 가격으로 비교한다고 고쳐야 한다). `2026-10-29-confluence-spec-gaps.md`에 한 줄 추가했다.
- 후속 작업: QA가 판정·가격 위치 TC 시나리오를 추가하면 연결 코드를 쓴다(지금은 `.feature`에 없음). 카테고리 대비(ROC-161)와 판정 카드 price는 2026-11-04 ROC-199에서 `proposed`에 더했다.

## 확인 필요
- `unit=day`일 때 기간 추이 판정 `basis`의 숫자(주 칸 전환율·구간과 주 월요일 날짜)는 응답에 없다. 응답의 `trend`·`trendIntervals`는 일 칸이고, 판정은 늘 주 칸으로 하기 때문이다. AI 인사이트 입력은 늘 `unit=week`라(ai PR #67 2절) AI 수치 검사와는 충돌하지 않지만, `basis`의 숫자는 응답에 있는 값만 쓴다는 규칙의 예외다. 화면에서 일별로 볼 때 근거 문장의 숫자가 표에 없다는 점을 frontend·ai와 확인한다.
- `basis`의 숫자 규칙(ai PR #67 6절)과 남은 숫자: 퍼센트(`25.0%`)는 응답의 0~1 값 × 100이고, "95% 구간"의 95는 고정 신뢰 수준(응답·설정에 없음)이다. AI 수치 검사가 이 둘을 허용하는지 ai 쪽과 확인해야 한다.
- 가격 위치 `unitPrice`·`amountUnit` 이름과 화면 사용(frontend 타입에는 네 필드만 있다). 공통 ADR-029·035·040의 "테스트 가격 − 중앙값" 문구를 100g(ml)당 가격으로 고칠지.
- 30·100명, 1.2배, 10%는 ADR-029 제안값이다. 확정되면 설정 기본값과 지표 정의 문서를 고친다.
- 판정 문구 전부(임시, `JudgementLabels`). 특히 데이터 없음일 때의 추이 판정 근거 문장은 이번에 정한 것이다.
- frontend 타입과 다른 점: `trendIntervals`·`segmentIntervals`의 `lower`·`upper`가 0명 칸에서 `null`(타입은 `Ratio`), `conversionInterval`은 없을 때 키를 빼지 않고 `null`, `sample.judgement`에 `code`가 더 있음, `judgements`는 타입에 없음. frontend 확인이 필요하다.
- `previous.viewRate`(2026-11-04 채움, 확인 필요): 직전 칸의 노출 대비 조회율을 칸의 실제 날짜 범위로 센다. 화면은 이 값과 기간 전체 `impression.viewRate`의 차이를 그리는데, 기간 전체는 마지막 칸을 포함한 값이라 "직전 칸 대비"가 아니라 "기간 전체 대비 직전 칸"이다(다른 카드의 core 값 대 `previous` 값 비교와 같은 방식). 마지막 칸(진행 중인 날·주)의 노출 대비 조회율은 응답에 없다. frontend가 마지막 칸과 직전 칸을 비교하려면 그 값이 따로 필요하다. 노출 이벤트 수집 범위(아래 두 항목)가 칸 값에도 그대로 영향을 준다.
- 끝나지 않은 주가 마지막 주일 때 "하락"이 나올 수 있는 위험(임시 규칙 4)을 화면 안내로 덮을지, 판정에서 뺄지.
- 노출 대비 조회율의 분자가 "기간 안 노출과 조회가 모두 있는 소비자"라서, 노출 이벤트가 빠지면(수집 누락) 조회자가 분자에서 빠져 비율이 낮게 나온다. 노출 수집 범위(아래 항목)를 frontend와 확인해야 한다.
- `impression` 이벤트가 소비자 행동 수집 범위(로그인 소비자만)와 같은지, 목록·검색 노출이 실제로 이벤트로 오는지는 frontend 수집 구현을 확인해야 한다.
