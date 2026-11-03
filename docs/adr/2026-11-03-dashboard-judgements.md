# 상품 지표의 서버 판정 묶음 proposed: 윌슨 구간·표본 단계·핵심 타깃·기간 추이·판정 카드·수집 점검

- 상태: 확정 (저장소 결정. 공통 ADR-029·040은 아직 제안이고, 두 ADR이 정하지 않은 필드 이름·`code` 추가·문구(임시)·임시 규칙·기준값 설정은 이 ADR에서 정했다)
- 날짜: 2026-11-03
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-138(선행 ROC-134~137), 공통 ADR-029(ADR 2026-10-30, 제안: 서버 판정 규칙)·ADR-040(ADR 2026-11-03, 제안: `proposed` 묶음·판정 형식)·ADR-037(판정 카드 key)·ADR-039(소표본 판정은 고른 기간 기준), 지표 정의 ROC-157(ai PR #57 초안) 2.3·3.4절, frontend `design/ROC-57` `src/pages/dashboard/dashboardTypes.ts`의 `ProposedDashboardMetrics`, [`2026-11-02-dashboard-core-metrics.md`](2026-11-02-dashboard-core-metrics.md), [`2026-11-02-dashboard-trend.md`](2026-11-02-dashboard-trend.md), [`2026-11-02-dashboard-segments.md`](2026-11-02-dashboard-segments.md), [`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md)

## 배경
ROC-138(대시보드·AI용 집계 API) 중 "서버 판정 계산"을 구현해야 했다. 판정 값은 서버가 계산한다(CLAUDE.md, AIR-009: AI에 계산을 맡기지 않는다).
판정 규칙의 근거는 공통 ADR-029(제안)뿐이다. 요구사항·MVP 문서에는 판정 기준값·문구 근거가 없다. ADR-029가 정한 것:
- 표본 충분도: 고유 조회자 30명 미만 판정 보류, 30~99명 예비, 100명 이상 판정 가능.
- 기간 추이: 첫 주와 마지막 주의 95% 구간이 겹치지 않으면 상승 또는 하락.
- 핵심 타깃: 고객군 조회자 30명 이상, 상대 반응(고객군 전환율 ÷ 전체 전환율) 1.2배 이상, 구간 하한 > 전체 전환율이면 후보.
- 수집 점검: 조회 없는 구매 비율(기간 안 `product_view` 없이 구매한 고유 소비자 ÷ 고유 구매자) 10% 초과면 점검.
- 전환율에 윌슨 95% 구간. KPI 노출 대비 조회율 = 고유 조회자 ÷ 고유 노출자(참고 지표, FR-047 Should).
- 30·100·1.2·10%는 시안 제안값이다.

공통 ADR-040(제안)은 판정 값을 metrics 응답의 `proposed` 묶음 아래 frontend 제안 이름으로 두고(모두 선택 필드), 공통 판정 형식을 `judgement = { tone: 'positive'|'neutral'|'caution'|'negative', label }`, 판정 카드를 `judgements[].{ key, label, judgement, basis }`(key는 sample·category·trend·target·price, ADR-037)로 제안했다.
지표 정의 초안 3.4절은 추이 칸을 끝나지 않은 칸도 "모든 칸을 그대로 쓴다"(서버 판정의 첫 주·마지막 주 비교 포함)고 했고, 2.3절은 조회 없는 구매 비율을 "대시보드 화면에는 내지 않는다"고 했다.

## 결정

### 범위와 위치 (사용자 결정 1·2)
- 넣는 것: 윌슨 95% 구간(상품 전체·추이 칸·고객군), 표본 충분도, 핵심 타깃 후보, 기간 추이 판정, 직전 칸 값, 노출과 노출 대비 조회율, 판정 카드 3장(sample·trend·target), 수집 점검(로그만).
- 넣지 않는 것: 카테고리 대비 `categoryBaseline`(ROC-161), 가격 위치 `pricePosition`(ROC-123), 가격 평가, 한 줄 요약 `summary[]`. 판정 카드 key `category`·`price`도 없다.
- 응답 `ProductMetricsResponse`의 마지막 필드 `proposed`(record `Proposed`)에 둔다. **늘 객체**이고, 계산할 수 없는 값은 `null`, 배열은 빈 배열이다. 기존 필드·순서·데이터 없음 모양은 바꾸지 않았다.
- 필드 이름은 frontend `ProposedDashboardMetrics`를 따른다: `conversionInterval`, `previous`, `impression`, `sample`, `trendIntervals`, `segmentIntervals`, `keyTargetGroups`, `judgements`(마지막은 frontend 타입에 없고 ADR-040의 판정 카드다).

### 공통 규칙
- 비율·구간 값은 모두 0~1이고 `conversionRate`와 같은 반올림이다: 소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거, 지수 표기 없음(`ConversionRate.rounded`).
- **판정 비교는 반올림 전 값으로 한다.** 응답에 낸 반올림 값으로 다시 비교하지 않는다(예: 구간 하한 0.3004와 전체 전환율 0.3은 응답에서 둘 다 0.3이지만 하한이 높다고 본다).
- 판정 형식 `judgement`는 frontend 형식(`tone`·`label`)에 코드 값 `code`를 더한 `{ code, tone, label }`이다(사용자 결정 3). 화면은 `code`로 분기하고 `label`을 그대로 보일 수 있다.
- 문구는 모두 **임시**다(사용자 결정 3). `dashboard/service/JudgementLabels` 한 곳에 모았다. 문장의 기준 숫자(30·100명, 1.2배)는 설정값에서 만든다. 퍼센트는 반올림한 0~1 값 × 100을 소수 첫째 자리로 쓴다(응답 값은 소수 셋째 자리까지라 다시 반올림되지 않는다: 0.181 → 18.1%. 더 긴 값이 들어와도 예외 없이 HALF_UP 한 번). 금지 표현(적정가 확정·구매력 단정·출시 성공 보장·실제 매출)을 쓰지 않는다.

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
- `sample = { judgement, label, shortLabel }`. `label`은 "표본 판정 가능 (100명 이상)", "표본 예비 (30~99명)", "표본 판정 보류 (30명 미만)"(숫자는 설정에서). `shortLabel` = `judgement.label`.

### 핵심 타깃 후보 (`keyTargetGroups`, `KeyTargetRule`)
- 연령대·성별·연령대×성별 모든 칸 중 (a) 소표본 아님(30명 이상) (b) 칸 전환율 ÷ 전체 전환율 ≥ 새 설정 `rocket.dashboard.key-target-lift`(1.2) (c) 칸 윌슨 하한 > 전체 전환율을 모두 채운 칸의 `group`.
- (b)는 고유 수를 그대로 곱해 비교한다(칸 구매자 × 전체 조회자 ≥ 배수 × 칸 조회자 × 전체 구매자). 정확히 1.2배인 경계에서 부동소수 오차가 나지 않는다. (c)는 반올림 전 하한과 전체 구매자 ÷ 전체 조회자를 비교한다.
- 전체 전환율이 `null`(조회자 0명)이거나 0이면 후보가 없다. 상품 전체가 소표본이면 후보를 비운다(고른 기간 기준으로 고객군 결론을 내지 않는다, ADR-039).
- 순서는 응답 `segments` 순서(연령대 → 성별 → 연령대×성별). 없으면 빈 배열.

### 직전 칸 (`previous`)
- 응답 `trend`(요청 `unit`)의 끝에서 두 번째 칸: 주 단위는 직전 주, 일 단위는 전날. `{ conversionRate, uniqueBuyers, uniqueViewers, viewRate }`는 그 칸 값 그대로이고, `uniqueBuyers`는 추이 칸의 뜻(전환한 조회자)이다. 칸이 2개 미만이면 `null`.
- `viewRate`는 칸별 노출 집계가 없어 **늘 `null`**이다(아래 확인 필요).

### 노출 (`impression`)
- frontend 타입 그대로 `{ uniqueViewers, viewRate }`. **`impression.uniqueViewers`는 고유 노출자**(기간 안 `impression` 이벤트의 서로 다른 소비자 수)이고 `core.uniqueViewers`(상세 조회자)와 뜻이 다르다(DTO 주석에 적음).
- `viewRate` = `core.uniqueViewers` ÷ 고유 노출자. 노출자 0명이면 `null`. 목록 노출 없이 상세로 들어온 조회자가 있으면 **1을 넘을 수 있고 자르지 않는다**. 노출만 있고 조회가 없으면(데이터 없음) 0이다. 운영 기간과 겹치지 않으면 0·`null`.
- 고유 노출자는 core SQL에 `impression`을 더해 한 번에 센다(`CoreCounts.uniqueImpressed`). 데이터 없음 판단 `hasEvents()`는 그대로 조회·구매만 본다. 조건 모양이 같아 V1 인덱스를 계속 탄다(`ProductMetricsQueryTests`).

### 기간 추이 판정 (`TrendJudgement`, 사용자 결정 4)
- 요청 `unit`과 관계없이 **늘 주 칸**(월요일 시작, Asia/Seoul)으로 판정한다. `unit=week`면 이미 센 `trend`를 쓰고, `unit=day`면 데이터가 있을 때만 같은 기간으로 추이 SQL을 주 단위로 한 번 더 부른다.
- 기간 경계에 일부만 걸친 주와 끝나지 않은 주도 그대로 쓴다(지표 정의 초안 3.4절).
- 순서: 주 칸 1개 이하 → `not_comparable`/neutral/"비교 불가", 첫 주·마지막 주 중 하나라도 소표본 → `insufficient`/neutral/"판정 보류", 첫 주 상한 < 마지막 주 하한 → `rising`/positive/"상승", 첫 주 하한 > 마지막 주 상한 → `falling`/caution/"하락", 그 밖 → `flat`/neutral/"변화 판정 없음"(첫 주 상한 = 마지막 주 하한처럼 맞닿으면 겹친 것으로 본다). 데이터 없음이면 `insufficient`. 가운데 주는 보지 않는다.

### 판정 카드 (`judgements`)
- 늘 3장, 순서 `sample`("표본 충분도") → `trend`("기간 추이") → `target`("핵심 타깃"). `basis`는 서버 문장(임시).
- sample: "고른 기간의 고유 조회자 {n}명입니다. 30명 미만은 판정 보류, 30~99명은 예비, 100명 이상은 판정 가능입니다." 판정은 `sample.judgement`와 같다.
- trend: rising "첫 주(10-19 주, 4일) 25.0%(18.1~33.4%)보다 마지막 주(11-09 주, 3일) 46.7%(38.9~54.6%)의 전환율 95% 구간이 높습니다.", falling은 "…낮습니다.", flat은 "첫 주(…) …와 마지막 주(…) …의 전환율 95% 구간이 겹쳐 변화를 판정하지 않습니다.", insufficient "첫 주 또는 마지막 주의 고유 조회자가 30명 미만이라 판정하지 않습니다.", not_comparable "고른 기간이 한 주 안이라 비교할 주가 없습니다.", 데이터 없음 "고른 기간에 수집된 조회·구매가 없어 판정하지 않습니다.". 주 이름은 월요일 `MM-dd` + " 주", 날 수는 그 칸의 `days`.
- target: 상품 전체가 소표본이면 `insufficient`/neutral/"판정 보류" + "고른 기간의 고유 조회자가 30명 미만이라 고객군 결론을 내리지 않습니다."(ADR-039). 후보가 있으면 `candidates`/positive/"후보 {k}개" + "{그룹 목록}: 조회자 30명 이상, 전체 전환율 대비 1.2배 이상, 95% 구간 하한이 전체 전환율({x}%)보다 높습니다.", 없으면 `none`/neutral/"후보 없음" + "조회자 30명 이상, 전체 전환율 대비 1.2배 이상, 95% 구간 하한이 전체 전환율({x}%)보다 높은 고객군이 없습니다."

### 수집 점검 (사용자 결정 5)
- 데이터가 있고 `uniqueBuyers > 0`일 때, 기간 안 구매했지만 같은 기간 안 `product_view`가 없는 고유 소비자 수를 SQL 하나로 센다(`ProductMetricsQuery.countBuyersWithoutView`, 같은 REPEATABLE READ 트랜잭션, 구매·조회 모두 V1 인덱스).
- 비율이 새 설정 `rocket.dashboard.collection-check-ratio`(0.1)를 **넘으면** WARN 로그 한 줄: `수집 점검: 조회 없는 구매 비율이 기준을 넘었습니다 productId={} from={} to={} ratio={} buyersWithoutView={}`. 상품 ID·기간·비율·건수만 쓰고 소비자 ID 등 개인 단위 값은 쓰지 않는다. 정확히 10%면 남기지 않는다(고유 수를 곱해 비교).
- 응답에는 넣지 않는다(지표 정의 초안 2.3절).

### 설정과 기동 검사
| 설정 | 기본값 | 잘못된 값 |
|---|---|---|
| `rocket.dashboard.judgeable-viewers` | 100 | `small-sample-viewers` 이하면 기동 실패(예비 단계가 없어짐) |
| `rocket.dashboard.key-target-lift` | 1.2 | 1 미만이거나 없으면 기동 실패(전체보다 낮은 반응이 "상대 반응 높음"이 됨) |
| `rocket.dashboard.collection-check-ratio` | 0.1 | 0~1 밖이거나 없으면 기동 실패 |

모두 ADR-029 제안값이라 코드에 상수로 두지 않는다. 기존 `SmallSampleRule`과 같이 생성자에서 검사한다.

### 쿼리와 응답 시간
- 지표 SQL은 최대 5개다(상품 조회 제외): core(고유 노출자 포함), trend, 주 칸 trend(`unit=day`이고 데이터가 있을 때만), segments, 수집 점검(고유 구매자가 있을 때만). 추가 쿼리는 2개다. 모두 V1 인덱스를 탄다. 계산은 이미 센 값으로 앱에서 한다(행을 읽어 오지 않는다). 대시보드 3초(NFR-010).
- 계산 로직은 Spring과 분리된 작은 클래스(`WilsonInterval`, `SampleStageRule`, `KeyTargetRule`, `TrendJudgement`, `CollectionCheckRule`, `JudgementLabels`)에 두고, `ProposedMetricsBuilder`가 묶는다.

### 응답 시간 측정 (2026-11-03, 대시보드 3초 확인)
측정용 테스트는 커밋하지 않았다(기본 빌드에서 50만 행을 넣으면 빌드가 10초 넘게 느려지고, 태그로 빼려면 `build.gradle` 테스트 설정을 바꿔야 해서). 같은 방법으로 다시 잴 수 있게 아래에 조건을 적는다.

- 환경: Testcontainers PostgreSQL 17(`postgres:17`, 기본 설정), 개발 PC(Windows, Docker Desktop). 데이터를 넣은 뒤 `analyze`. 한 번 실행해 캐시가 찬 상태(모든 버퍼 `shared hit`)다.
- 데이터: 4주(2026-10-12 ~ 11-08). 대상 상품 `impression` 50,000행(고유 20,000명)·`product_view` 5,000행(고유 4,000명)·`virtual_purchase` 1,000행(고유 1,000명, 그중 150명은 조회 없음). 다른 상품 50개에 10,000행씩 500,000행(impression 80%·product_view 15%·cart_add 5%). `behaviorEvent` 전체 561,380행(같이 실행된 Cucumber 시나리오 행 포함). 소비자 30,000명.
- SQL별 `EXPLAIN (ANALYZE, BUFFERS)` 실행 시간(두 번째 실행, 첫 실행은 괄호). 모두 V1 인덱스 `behaviorEvent_productId_eventType_occurredAt_idx`를 쓰고(Bitmap Index Scan) `Seq Scan`이 없다.

| SQL | 실행 시간 | 인덱스 사용 | 읽은 행 |
|---|---|---|---|
| core(고유 노출자 포함) | 22.9 ms (23.1) | 1곳 | 56,000 |
| trend(day) | 5.5 ms (11.9) | 2곳(조회·구매) | 6,000 |
| 주 칸 trend(week) | 5.7 ms (5.2) | 2곳 | 6,000 |
| segments | 4.7 ms (4.6) | 1곳 | 6,000 |
| 수집 점검 | 1.4 ms (1.2) | 2곳(구매·조회, Hash Anti Join) | 6,000 |

- metrics API 전체(MockMvc, 토큰 검증·상품 조회·JSON 직렬화 포함): `unit=day`(SQL 5개) 59~69 ms, `unit=week`(SQL 4개) 56~59 ms. 3초보다 훨씬 짧다.
- 해석과 남은 위험(고치지 않음):
  - core가 가장 무겁다. `impression`을 더해 읽는 행이 약 6,000행에서 56,000행으로 늘었고, `count(distinct)` 정렬(메모리 quicksort 약 4MB)이 대부분이다. 노출이 상품당 수십만 행으로 늘면 이 SQL이 먼저 느려진다.
  - 테스트 데이터는 상품별로 한꺼번에 넣어 한 상품의 행이 디스크에 모여 있다(core의 heap 블록 927개). 실제로는 여러 상품 이벤트가 시간순으로 섞여 들어오므로 같은 행 수라도 읽는 블록이 많고, 캐시가 비어 있으면(cold) 더 느리다. 이번에는 cold 측정과 운영 DB 사양 측정을 하지 않았다.

### 임시 규칙 (정해지면 고친다)
1. **x > n 자르기**: 상품 전체·고객군의 고유 구매자에는 기간 안에 조회하지 않은 구매자도 들어가 x > n일 수 있다. 윌슨 구간은 x를 n으로 잘라 계산한다(비율이 1을 넘으면 식이 성립하지 않는다). 핵심 타깃의 상대 반응(b)은 자르지 않은 고유 수로 비교한다.
2. **반올림 전 비교**: 위 공통 규칙.
3. **주 칸 판정**: `unit`과 관계없이 주 칸. 일 단위 첫날·마지막 날 비교는 하지 않는다.
4. **끝나지 않은 주 위험**: 끝나지 않은 마지막 주(예: 오늘이 수요일이면 3일 칸)는 그 주의 조회자 중 아직 7일 전환 기간이 지나지 않은 사람이 많아 전환율이 낮게 잡힌다. 그래서 실제로는 변화가 없어도 **"하락"이 나올 수 있다.** 첫 주가 일부만 걸친 주(진열일이 주 중간)여도 같은 칸을 그대로 쓴다. 초안 3.4절대로 그대로 두고, 화면은 `days`로 "일부 기간"임을 보일 수 있다.
5. **`viewRate` > 1 허용**: 노출 없이 상세로 들어온 조회자(직접 링크 등)가 있으면 1을 넘는다. 자르지 않는다.
6. **`previous.viewRate` `null`**: 칸별 노출 집계가 없다.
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
- 바뀌는 것: `ProductMetricsResponse`(`proposed`와 `Proposed`·`Interval`·`PeriodInterval`·`GroupInterval`·`Previous`·`Impression`·`Judgement`·`Sample`·`JudgementCard`), `ProductMetricsQuery`(CORE_SQL에 `impression`·`CoreCounts.uniqueImpressed`, `countBuyersWithoutView`), `ProductMetricsService`(주 칸 추이, 판정 묶음, 수집 점검 로그), 새 `dashboard/service` 클래스(`WilsonInterval`, `SampleStage`, `SampleStageRule`, `KeyTargetRule`, `TrendJudgement`, `JudgementTone`, `JudgementLabels`, `CollectionCheckRule`, `ProposedMetricsBuilder`), `ConversionRate.rounded`, `SmallSampleRule.minViewers`, `application.properties`(설정 3개), 테스트, README.
- 바꾸지 않은 것: 기존 응답 필드·순서·값, 데이터 없음 판단(조회·구매만), 확인 순서·오류 코드, 마이그레이션, `.feature` 파일.
- frontend: `proposed`의 값으로 카드 보조 줄·판정 카드·핵심 타깃 강조를 그린다. `proposed`는 늘 있지만 안의 값은 `null`·빈 배열일 수 있다.
- AI: 판정 값은 서버가 계산한 것이다. AI 입력에 넘길지는 ROC-138의 다른 부분(AI용 집계)에서 정한다.
- 수정해야 할 문서: 백엔드 API 명세서 §10(`proposed`), 지표 정의 문서(판정 규칙·임시 규칙), 공통 ADR-029·040(필드 이름·`code` 추가·`judgements` 위치). `2026-10-29-confluence-spec-gaps.md`에 한 줄 추가했다.
- 후속 작업: QA가 판정 TC 시나리오를 추가하면 연결 코드를 쓴다(지금은 `.feature`에 없음). 카테고리 대비(ROC-161)·가격 위치(ROC-123)는 각 작업에서 `proposed`에 더한다.

## 확인 필요
- 30·100명, 1.2배, 10%는 ADR-029 제안값이다. 확정되면 설정 기본값과 지표 정의 문서를 고친다.
- 판정 문구 전부(임시, `JudgementLabels`). 특히 데이터 없음일 때의 추이 판정 근거 문장은 이번에 정한 것이다.
- frontend 타입과 다른 점: `trendIntervals`·`segmentIntervals`의 `lower`·`upper`가 0명 칸에서 `null`(타입은 `Ratio`), `conversionInterval`은 없을 때 키를 빼지 않고 `null`, `sample.judgement`에 `code`가 더 있음, `judgements`는 타입에 없음. frontend 확인이 필요하다.
- `previous.viewRate`: 칸별 노출 집계가 없어 `null`이다. 최근 칸의 노출 대비 조회율도 응답에 없어(현재 `impression.viewRate`는 기간 전체) 화면이 직전 칸과 비교할 수 없다. 칸별 노출을 셀지 frontend와 정해야 한다.
- 끝나지 않은 주가 마지막 주일 때 "하락"이 나올 수 있는 위험(임시 규칙 4)을 화면 안내로 덮을지, 판정에서 뺄지.
- `impression` 이벤트가 소비자 행동 수집 범위(로그인 소비자만)와 같은지, 목록·검색 노출이 실제로 이벤트로 오는지는 frontend 수집 구현을 확인해야 한다.
