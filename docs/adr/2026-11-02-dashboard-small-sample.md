# 상품 지표의 소표본·데이터 없음: core·trend의 smallSample과 기준값 설정

- 상태: 확정
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-137(에픽 ROC-9, 선행 ROC-134·135), 지표 정의 ROC-157(ai PR #57 초안) 2.2·4·5.1~5.3·7절, Confluence 백엔드 API 명세서 §10·§13 · 요구사항정의서 BR-009 · 공통 ADR-016·029·039(소표본 판정은 고른 기간 기준, 2026-11-03), [`2026-11-02-dashboard-core-metrics.md`](2026-11-02-dashboard-core-metrics.md), [`2026-11-02-dashboard-trend.md`](2026-11-02-dashboard-trend.md), TC-DASH-004·010(backend PR #90, 병합 전)

## 배경
ROC-137 완료 기준은 "기준값에 따라 소표본·데이터 없음이 구분된다"이다. 할 일은 합의한 고유 조회자 기준으로 소표본 여부를 판단하고, 데이터 없음 상태를 구분하는 것이다.
공통 ADR-016은 "고유 조회자 30명 미만" 소표본 기준을 제안 상태로 두고 설정값으로 두라고 했다. 지표 정의 초안 5.1절은 "정확히 30명은 소표본이 아니다", "상품 전체, 추이의 각 일·주, 각 고객군에 따로 적용한다", "기준값은 설정으로 둔다(ROC-137)"이고, 상품 전체 값에도 `core.smallSample`을 넣자고 제안했다(초안 PR 리뷰에서 넣기로 답함). 7절 응답 예의 `core`에 `smallSample`이 있다.
데이터 없음은 초안 5.3절이 "조회 기간 안에 `product_view`와 `virtual_purchase`가 모두 0건", 응답은 "`core` 값 모두 0, `conversionRate` `null`, `trend`·`segments` 빈 배열"로 정했다. ROC-134·135가 이미 이 모양으로 응답하는지 확인이 필요했다.
API 명세서 §10 응답 예에는 고객군별 `smallSample`만 있고(초안 5.1절 기준), `core`·`trend`의 소표본 표시는 없다.

## 결정

### 판정 규칙과 설정
- 소표본 = **고유 조회자 < 기준값**. 정확히 기준값이면 소표본이 아니다. 조회 수·구매 수는 보지 않는다(조회 58번이어도 고유 조회자 29명이면 소표본).
- 기준값은 설정 `rocket.dashboard.small-sample-viewers`, 기본 `30`(`application.properties`). 30명은 제안값이라 코드에 상수로 두지 않는다. 1보다 작으면 기동하지 않는다(0이면 조회자 0명도 소표본이 아니게 되어 초안 4절과 맞지 않는다).
- 판정은 `dashboard/service/SmallSampleRule`(빈) 한 곳에 둔다. 상품 전체·추이 칸·고객군 칸(ROC-136의 `SegmentCells`)이 모두 같은 클래스를 주입받아 쓴다. 서버만 판정한다(AI에 맡기지 않는다).

### 응답
- `core.smallSample`(boolean): 상품 전체의 `core.uniqueViewers`로 판단한다. `core`의 마지막 필드다(초안 7절 모양).
- `trend[].smallSample`(boolean): 그 칸의 `uniqueViewers`(초안 3.4절의 "칸 고유 조회자")로 판단한다. 칸의 마지막 필드(`conversionRate` 뒤)다. `core`와 따로 판단하므로 `core`는 소표본이 아니어도 칸은 소표본일 수 있다(예: 1주차 20명·2주차 다른 15명 → `core` 35명 `false`, 두 칸 `true`).
- 조회자가 없는 칸(0 칸)과 조회 없이 구매만 있는 칸은 고유 조회자 0명이라 `true`다.

### 데이터 없음 (초안 5.3절) — 확인 결과
- ROC-134·135 코드가 이미 5.3절대로 응답한다. 기간 안 `product_view`·`virtual_purchase`가 0건(`impression`·`cart_add`만 있는 경우 포함)이거나 운영 기간과 겹치지 않으면 `core` 값 모두 0, `conversionRate` `null`(키는 있음), `trend` `[]`이다. 그대로 두고 테스트로 모양을 고정했다(`ProductSmallSampleApiTests`).
- 데이터 없음일 때 `core.smallSample`은 **`true`**다(고유 조회자 0 < 30). 문서끼리 모순은 없다고 판단했다.
  - 5.3절 "`core` 값 모두 0"은 숫자 지표(`views`·`purchases`·`uniqueViewers`·`uniqueBuyers`)를 말하고, `smallSample`은 숫자가 아니라 판정 결과다.
  - 4절이 조회자 0명 고객군을 `smallSample` true로 정했으므로, 같은 규칙을 상품 전체에 쓰면 `true`가 맞다. 데이터 없음만 예외로 `false`를 주면 "조회자 0명인데 표본이 충분하다"는 뜻이 되어 화면·AI가 잘못 쓸 수 있다.
  - 화면은 데이터 없음(`core.views`·`core.purchases` 0 또는 `trend` `[]`)을 먼저 보고 "아직 수집된 반응이 없습니다."를 보인다. 소표본 표시는 데이터가 있을 때만 의미가 있다.
- 데이터 없음을 따로 알리는 필드(`noData` 등)는 더하지 않았다. 명세·초안에 없고, 위 값으로 구분된다.
- 고객군 `segments`(ROC-136, develop 병합됨)의 칸마다 `smallSample`을 같은 규칙으로 더한다. 데이터 없음이면 세 배열이 비어 칸이 없고, 그 밖에는 0명 고객군 칸도 빼지 않으므로 그 칸은 `smallSample` true다(초안 4절).

## 고려한 대안
- 기준 30을 코드 상수로: ADR-016이 제안 상태·설정값으로 두라고 해서 설정으로 했다.
- `@ConfigurationProperties`(`rocket.dashboard` 묶음): 같은 접두의 기존 설정(`trend-conversion-window`)이 `@Value`라 방식을 맞췄다. 대시보드 설정이 더 늘면 묶는다.
- "30명 이하"(이하): 초안 5.1절 "정확히 30명은 소표본이 아니다"대로 미만으로 했다.
- 데이터 없음이면 `core.smallSample`을 `false`나 `null`로: 위 이유로 `true`로 했다. `null`은 boolean 필드의 모양을 바꿔 FE가 경우를 하나 더 다뤄야 한다.
- 추이 칸의 판단을 `core` 값으로: 초안 5.1절이 칸마다 따로 적용하라고 정했다.
- 판정을 `TrendCells`·서비스 안에 직접(`< 30`): 고객군(ROC-136)도 같은 규칙을 써야 해서 작은 클래스로 뺐다.

## 영향
- 바뀌는 것: 새 `dashboard/service/SmallSampleRule`, `ProductMetricsResponse`(`Core.smallSample`, `TrendPoint.smallSample`), `ProductMetricsService`(규칙 주입, `core.smallSample`), `TrendCells.fill`(규칙을 받아 칸마다 판정), `application.properties`(`rocket.dashboard.small-sample-viewers=30`), 테스트(`SmallSampleRuleTests`, `ProductSmallSampleApiTests`, `ProductSmallSampleThresholdApiTests`(기준 10명 설정), 기존 `ProductMetricsApiTests`·`ProductTrendApiTests`·`TrendCellsTests`·`ProductMetricsServiceTests`의 응답 필드 반영), README.
- 바꾸지 않은 것: 집계 SQL, 마이그레이션, 기간 해석·확인 순서·오류 코드, 데이터 없음 판정(ROC-134·135 그대로), `.feature` 파일.
- frontend: `core.smallSample`·`trend[].smallSample`이 `true`면 값은 보이되 "표본 적음" 표시와 고유 조회자 수를 함께 보이고, 순위·강조색을 주지 않는다(초안 5.2절, FR-038). 데이터 없음 화면이 소표본 표시보다 먼저다.
- 수정해야 할 문서: 백엔드 API 명세서 §10(`core.smallSample`, `trend[].smallSample`, 기준값 설정). `2026-10-29-confluence-spec-gaps.md`에 한 줄 추가했다.
- 후속 작업: 고객군 칸 `smallSample`(ROC-136이 develop에 병합된 뒤 이 작업에서 같은 규칙으로 더함), TC-DASH-009·010 `@todo` 제거와 연결 코드(backend PR #90 병합 뒤 이 작업에서 함)는 끝났다. TC-DASH-004 데이터 없음 시나리오는 ROC-136에서 연결됐다. 남은 후속: ROC-138(판정·AI 입력)이 같은 `smallSample`을 쓴다.

## 확인 필요
- 30명은 제안값이다(ADR-016, BR-009). 확정되면 설정 기본값, 지표 정의 문서, ai 저장소의 경계 테스트 데이터(29·30·31명), `.feature` 예시를 함께 고친다.
- 고객군 적용: 같은 규칙·같은 설정을 쓴다. 고객군마다 다른 기준이 필요한지는 정하지 않았다.
- 표본 단계(ADR-029, 제안: 30명 미만 판정 보류 · 30~99명 예비 · 100명 이상 판정 가능): 이번에는 소표본 여부(boolean)만 응답한다. 30~99명 "예비" 단계를 응답에 낼지(필드·이름)와 서버 판정(ROC-138 등)에서 쓸지는 ADR-029 확정 뒤 정한다.
- 데이터 없음일 때 `core.smallSample` `true`는 이 ADR의 판단이다. 지표 정의 초안 5.3절에 명시할지 확인이 필요하다.
- API 명세서 §10의 `smallSample` 원문은 초안 5.1절의 요약("지금 API 예시에는 고객군별 플래그만 있다")으로 확인했고, Confluence 원문과 직접 대조하지 않았다.
