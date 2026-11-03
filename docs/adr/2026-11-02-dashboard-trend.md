# 상품 지표의 일·주 추이: GET /company/products/{productId}/metrics의 trend 산식·칸·빈 칸 규칙

- 상태: 확정(일부 대체됨 → [2026-11-02-product-hidden-at.md](2026-11-02-product-hidden-at.md): 내린 상품의 운영 기간 끝은 `hiddenAt`의 KST 날짜 · [`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md): 칸마다 `smallSample` 추가)
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-135(에픽 ROC-9, 선행 ROC-134), 지표 정의 ROC-157(ai PR #57 초안) 3.1~3.4·5.3·6·7절, Confluence 백엔드 API 명세서 §10 · 요구사항정의서 FR-035·BR-010·NFR-010 · 공통 ADR-010·016, [`2026-11-02-dashboard-core-metrics.md`](2026-11-02-dashboard-core-metrics.md), TC-DASH-007

## 배경
ROC-135는 "운영 기간의 일별·주별 지표 추이를 집계한다"이고, 완료 기준은 "선택한 기간에 맞는 일별·주별 결과를 반환한다"이다. 날짜·주 경계는 Asia/Seoul, 주는 월요일 시작이다(ADR-010·016).
API 명세서 §10 원문은 "`trend` | 일 또는 주마다 조회 수·구매 수·고유 조회자 수·고유 구매자 수·전환율. 주는 월요일 시작일로 표시"까지이고, 칸의 산식, 주 중간에 걸친 기간, 빈 날, 데이터 없음일 때의 모양은 정하지 않았다. 응답 예에 `days`도 없다.
지표 정의 초안(ROC-157, ai PR #57, 병합 전)은 3.4절에서 추이의 전환을 "조회한 칸에 귀속"하는 규칙을 정했다. 일·주처럼 짧은 칸에서는 조회와 구매가 다른 칸에 떨어질 수 있어(일요일에 보고 월요일에 삼), 기간 안 구매자로 세면 칸의 전환율이 1을 넘거나 0이 되기 때문이다. 대시보드·AI가 같은 숫자를 쓰도록 이 초안을 기준으로 삼았다.
기간 해석(양 끝 포함, 생략 시 운영 기간, 운영 기간과 겹치는 부분만), 확인 순서, `unit` 검증은 ROC-134 결정을 그대로 쓴다.

## 결정

### 응답
- 응답 끝에 `trend` 배열을 더한다. 칸은 `range.unit`(`day` 기본·`week`)에 따라 하루 또는 한 주다. 날짜 오름차순이다.
- 칸 필드: `period`, `days`, `views`, `purchases`, `uniqueViewers`, `uniqueBuyers`, `conversionRate`(초안 7절 모양). `smallSample`(ROC-137 → [`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md))·`segments`(ROC-136)는 넣지 않았다.

### 칸 산식 (초안 3.4절)
칸 T, 조회 범위 R(요청 기간 중 운영 기간과 겹친 계산 기간) 기준이다.

| 키 | 산식 |
| --- | --- |
| `views` | T 안 `product_view` 행 수 |
| `purchases` | T 안 `virtual_purchase` 행 수(구매한 날짜 기준, `quantity` 합이 아님) |
| `uniqueViewers` | T 안에 `product_view`가 있는 소비자 수 |
| `uniqueBuyers` | **전환한 조회자**: T의 고유 조회자 중, T 안 첫 조회 시각 이상·첫 조회 + 전환 기간 미만에 이 상품의 `virtual_purchase`가 있는 소비자 수 |
| `conversionRate` | `uniqueBuyers ÷ uniqueViewers`. ROC-134의 `ConversionRate` 그대로(소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거, 고유 조회자 0이면 `null`) |

- 구매는 T 밖(다음 칸, R의 끝 뒤)이어도 된다. 그래서 구매를 찾는 시간 범위는 R 시작 ~ R 끝 + 전환 기간이다.
- 첫 조회보다 앞선 구매는 세지 않는다. 같은 칸에서 여러 번 봤으면 **첫** 조회부터 잰다.
- 한 소비자가 여러 칸에서 조회했으면 칸마다 따로 판단한다. 같은 구매가 두 칸의 전환이 될 수 있다.
- `impression`·`cart_add`, 다른 상품의 구매는 쓰지 않는다.

### `core.uniqueBuyers`와 뜻이 다르다
- `core.uniqueBuyers`는 ROC-134 그대로 "R 안에 구매한 소비자 수"이고, 바꾸지 않았다.
- 추이의 `uniqueBuyers`는 "전환한 조회자 수"다. 이름은 명세 §10·초안 7절을 따랐지만 뜻이 다르다. 코드에서는 SQL 결과를 `convertedViewers`(`ProductMetricsQuery.TrendCounts`)로 받고, 응답 record(`ProductMetricsResponse.TrendPoint`)와 서비스 주석에 차이를 적었다.
- 칸별 `views`·`purchases`를 더하면 `core`와 같다. 칸별 고유 수를 더하면 `core`보다 클 수 있다(화면·AI는 더해서 전체 값으로 쓰지 않는다).
- 초안 3.4 예(C1~C6, 주 단위)에서 1주차 4·3·0.75·구매 1, 2주차 3·2·0.667·구매 3, `core` 고유 조회자 6·고유 구매자 4·0.667·구매 4를 테스트로 확인한다.

### 전환 기간 (설정)
- 설정 키 `rocket.dashboard.trend-conversion-window`, 기본값 `7d`(168시간, `application.properties`). 0 이하면 기동하지 않는다. 바꾸면 지표 정의 문서도 고친다.
- 경계: **첫 조회 시각 이상, 첫 조회 + 168시간 미만**이다. 168시간 정각의 구매는 전환이 아니다. 같은 시각(0시간)의 구매는 전환이다. 테스트는 0시간·1시간·167시간·168시간 − 1µs(전환), 168시간·168시간 + 1µs·169시간(전환 아님)을 본다.

### 날짜·주 경계와 `period`·`days` (초안 3.3절)
- 날짜 D = `occurredAt`이 D 00:00 KST 이상 D+1 00:00 KST 미만. 주는 월요일 00:00 KST에 시작한다.
- `period`: 일 단위는 그 날짜, 주 단위는 그 주 월요일. R이 주 중간에 시작하거나 끝나면 그 주는 R 안의 날만 세고, `period`는 그래도 그 주 월요일이다.
- `days`: 그 칸에서 센 날 수. 일 단위 1, 주 단위 1~7. 예: R 10-29(목)~11-03(화), 주 단위 → `period` 10-26 `days` 4, `period` 11-02 `days` 2. 초안 3.3절이 "제안"으로 둔 필드를 넣었다.

### 빈 칸과 데이터 없음 (초안 3.1·5.3절)
- 데이터가 있으면 R 안의 모든 날(주)을 칸으로 내보내고, 이벤트가 없는 칸은 0 값·`conversionRate` `null`(키는 있음)로 채운다.
- 데이터 없음 = R 안에 `product_view`와 `virtual_purchase`가 모두 0건(`core.views`·`core.purchases` 모두 0). 이때 `trend`는 빈 배열 `[]`이다. `impression`·`cart_add`만 있어도 데이터 없음이다.
- 조회 없이 구매만 있는 R(R 전에 보고 R 안에 산 경우)은 데이터 없음이 아니다. 그 칸은 `purchases`만 있고 `uniqueViewers` 0·`conversionRate` `null`이다.
- 운영 기간과 겹치지 않는 요청도 `trend`는 빈 배열이다(`core` 0, `conversionRate` `null`, `range`는 요청 기간 — ROC-134 그대로).
- **TC-DASH-007 두 번째 시나리오("운영 기간 밖의 날짜는 추이에 나오지 않는다")와 다르다.** 그 시나리오는 이벤트를 넣지 않고 "추이의 첫 날짜는 2026-10-26이고 마지막 날짜는 2026-11-08이다"를 기대한다. 위 규칙으로는 데이터 없음이라 `trend`가 빈 배열이어서 통과할 수 없다. 그래서 이 시나리오는 `@todo`로 남겼고(연결 코드는 썼다), QA에 시나리오 수정(이벤트 1건 추가 등)을 요청할 예정이다. 이벤트 1건이 있으면 첫 칸 10-26·마지막 칸 11-08인 것은 일반 테스트(`ProductTrendApiTests.trendStaysInsideOperatingPeriod`)로 확인한다.

### 계산 위치와 성능 (NFR-010, 3초)
- SQL 한 번으로 칸별 값을 센다(`ProductMetricsQuery.countTrend`). 이벤트 행을 앱으로 읽어 오지 않는다.
  - 칸 = `date_trunc(unit, "occurredAt" at time zone 'Asia/Seoul')::date`. PostgreSQL `week`는 ISO 주(월요일 시작)다. `unit` 값(`day`·`week`)을 그대로 넘긴다.
  - 칸·조회자별 첫 조회 시각(`min("occurredAt")`)과 전환 여부(구매와 `consumerId` 조인, 시각 조건)도 SQL에서 구한다.
  - `behaviorEvent`를 두 번(조회·구매) 읽고, 둘 다 상품 같음·이벤트 종류 하나·발생 시각 범위라 V1 인덱스 `("productId","eventType","occurredAt")`를 탄다. `ProductMetricsQueryTests`가 실행 계획에서 인덱스 2번 사용·순차 탐색 없음을 확인한다.
- 빈 칸 채우기, `period`·`days` 계산은 서비스(`TrendCells`)가 한다. SQL이 R의 칸이 아닌 `period`를 돌려주면(경계가 서로 다르다는 뜻) 숨기지 않고 오류로 끝낸다.
- 데이터 없음이면 추이 SQL을 부르지 않는다.
- core 쿼리와 trend 쿼리는 한 트랜잭션에서 `REPEATABLE READ`(읽기 전용)로 실행해 같은 스냅샷을 본다. 두 쿼리 사이에 들어온 이벤트가 한쪽에만 잡혀 "칸별 `views`·`purchases` 합 = `core`"가 깨지지 않게 하려는 것이다. 읽기 전용이라 PostgreSQL에서 직렬화 실패는 나지 않는다. 동시 기록은 테스트로 재현하지 않았다.

## 고려한 대안
- 추이의 `uniqueBuyers`를 칸 안 구매자로(`core`와 같은 뜻): 주를 넘긴 구매가 다음 칸에 들어가 칸의 전환율이 1을 넘거나 0이 될 수 있다. 초안 3.4절대로 조회 칸에 귀속했다.
- 추이 필드 이름을 `convertedViewers`로: 명세 §10·초안 7절이 `uniqueBuyers`라 응답 이름은 그대로 두고 뜻 차이를 문서·주석에 적었다.
- 168시간 정각도 전환(이하): 날짜·기간 경계(이상·미만)와 같은 반열린 구간으로 맞췄다. 1일 칸 7개를 이어 붙이면 정확히 7일이 된다.
- 데이터 없음이어도 0 칸을 채움: 초안 5.3절이 빈 배열로 정했다. 화면은 이때 "아직 수집된 반응이 없습니다."를 보인다.
- 주 칸 `period`를 R 시작일로: 초안 3.3절대로 월요일로 두고, 일부만 걸친 주는 `days`로 알린다.
- 이벤트를 앱으로 읽어 칸을 나눔: 대시보드 3초(NFR-010)와 팀 규칙(SQL 집계)에 맞지 않아 SQL에서 칸과 첫 조회 시각을 구했다.
- 칸마다 구매를 상관 서브쿼리(`exists`)로 찾음: 조회자 칸마다 인덱스를 다시 읽어 조회자가 많으면 느려진다. 구매 범위를 한 번 읽고 `consumerId`로 조인했다.

## 영향
- 바뀌는 것: `dashboard`의 `ProductMetricsResponse`(`trend`, `TrendPoint`), `ProductMetricsQuery`(`countTrend`가 `MetricsUnit`을 받음, `TrendCounts`, `CoreCounts.hasEvents`), `ProductMetricsService`(전환 기간 설정, 추이 연결, 지표 조회 트랜잭션 `REPEATABLE READ`), `MetricsUnit`(`periodStart`), 새 `TrendCells`, `application.properties`(`rocket.dashboard.trend-conversion-window`), 테스트(`ProductTrendApiTests`·`TrendCellsTests`·`ProductMetricsServiceTests`, `ProductMetricsQueryTests` 추이 계획, `ProductMetricsApiTests` 응답 키), TC-DASH-007 첫 시나리오 `@todo` 제거와 `bdd/DashboardSteps`·`ParameterTypes`(`{instant}`), README.
- 바꾸지 않은 것: 마이그레이션, 기간 해석·확인 순서·오류 코드, `core`의 뜻.
- frontend: `trend`가 빈 배열이면 데이터 없음 화면. 주 단위 칸은 `period`(월요일)와 `days`로 일부만 걸친 주를 표시할 수 있다. 추이의 `uniqueBuyers`·`conversionRate`는 "전환한 조회자" 기준이라 칸을 더해 전체 값으로 쓰지 않는다. 끝난 지 7일이 안 된 칸은 그 뒤 구매로 값이 조금 오를 수 있다(초안 3.4절, 따로 표시하지 않음).
- 수정해야 할 문서: 백엔드 API 명세서 §10(`trend` 칸 필드·`days`·산식·빈 칸·데이터 없음). `2026-10-29-confluence-spec-gaps.md`에 한 줄 추가했다.
- 후속 작업: ROC-136(`segments`), ROC-137(`smallSample` — 추이 칸마다 적용, 초안 5.1절 → [`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md)), ROC-138(비교·AI 입력), QA에 TC-DASH-007 두 번째 시나리오 수정 요청.

## 확인 필요
- 지표 정의 초안(ai PR #57)은 병합 전이다. 3.4절 산식·전환 기간·`days`가 바뀌면 이 API와 테스트를 맞춘다.
- ~~`product."hiddenAt"`이 없어 내린 상품도 운영 기간 끝은 오늘이다.~~ ROC-178에서 해결: 내린 상품의 운영 기간 끝은 `hiddenAt`의 KST 날짜(오늘을 넘지 않음)라 추이도 내린 날의 칸에서 끝난다. 주 단위면 마지막 칸은 내린 날이 속한 주이고 `days`는 그 주에서 내린 날까지다(`2026-11-02-product-hidden-at.md`).
- 주 단위 첫 칸의 `period`가 진열일 이전 월요일일 수 있다(예: 수요일 10-28 진열 → `period` 10-26, `days` 5). FR-035 "운영 기간 밖 날짜는 표시되지 않는다"와 충돌하는지, 화면이 `period` 대신 실제 시작일을 보여야 하는지 FE·기획 확인이 필요하다. 지금은 초안 3.3절대로 월요일을 준다.
- TC-DASH-007 두 번째 시나리오(이벤트 없음 + 칸 기대)는 데이터 없음 규칙과 맞지 않아 `@todo`다. QA(박태정)에 수정 요청 예정.
- 전환 기간 경계(168시간 미만)는 문서에 없어 이 ADR에서 정했다. 초안에 반영할지 확인이 필요하다.
- 3초 응답(NFR-010)은 인덱스 사용만 테스트로 확인했고, 실제 규모의 부하 측정은 하지 않았다.
