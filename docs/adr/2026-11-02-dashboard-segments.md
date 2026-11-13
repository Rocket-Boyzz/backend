# 상품 지표의 고객군: GET /company/products/{productId}/metrics의 segments 산식·칸·순서·데이터 없음 모양

- 상태: 확정(일부 대체됨 → [`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md): 고객군 칸 `smallSample`)
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-136(에픽 ROC-9, 선행 ROC-134), 에픽 09-05, 지표 정의 ROC-157(ai PR #57 초안) 1·2·4·5.3·7절, Confluence 백엔드 API 명세서 §4·§10 · 요구사항정의서 FR-036·BR-005 · 공통 ADR-016·027, [`2026-11-02-dashboard-core-metrics.md`](2026-11-02-dashboard-core-metrics.md), [`2026-11-02-dashboard-trend.md`](2026-11-02-dashboard-trend.md), TC-DASH-004·009

## 배경
ROC-136은 "연령대별·성별 및 연령대×성별 지표를 집계한다"이고, 완료 기준은 "각 고객군과 교차 고객군 지표를 조회할 수 있다"이다.
API 명세서 §10 응답 예에는 `segments`가 있고 칸마다 `smallSample`이 있지만, 산식, 칸 수·순서, 조회자 0인 칸, 데이터 없음일 때의 모양은 정하지 않았다. §4의 연령대는 6구간 옛 표기다.
지표 정의 초안(ROC-157, ai PR #57, 병합 전) 4·7절은 `segments`를 `{ ageGroup, gender, ageGroupGender }` 객체로 두고, 연령대 5·성별 2·교차 10칸을 고정 순서로 내보내며 조회자 0인 칸도 빼지 않는다고 정했다. 대시보드·AI가 같은 숫자를 쓰도록 이 초안을 기준으로 삼았다.
기간 해석·확인 순서·오류는 ROC-134, 데이터 없음 판정은 ROC-135와 같다.

## 결정

### 응답
- 응답 끝에 `segments` 객체를 더한다: `{ "ageGroup": [...], "gender": [...], "ageGroupGender": [...] }`.
- 칸 필드는 `group`, `uniqueViewers`, `uniqueBuyers`, `rate` 네 개다. 비율 키는 `rate`다(`conversionRate`가 아님, 초안 7절).
- `smallSample`은 넣지 않는다(아래 "넣지 않은 것"). → ROC-137에서 대체: 고객군 칸마다 `smallSample`을 더했다([`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md)).

### 산식 (초안 2절, core와 같음)
조회 범위 R(요청 기간 중 운영 기간과 겹친 계산 기간), 고객군 G에 대해:

| 키 | 산식 |
| --- | --- |
| `uniqueViewers` | R 안에 G 값으로 기록된 `product_view`의 서로 다른 `consumerId` 수 |
| `uniqueBuyers` | R 안에 G 값으로 기록된 `virtual_purchase`의 서로 다른 `consumerId` 수. 반복 구매는 1명 |
| `rate` | `uniqueBuyers ÷ uniqueViewers`. ROC-134의 `ConversionRate` 그대로(소수 셋째 자리 HALF_UP 한 번, 끝의 0 제거, 고유 조회자 0이면 `null`) |

- 추이의 전환 기간(7일)과는 관계없다. 고객군은 `core`처럼 "기간 안 구매자"다.
- `impression`·`cart_add`, 다른 상품, R 밖 이벤트는 쓰지 않는다.
- 조회 없이 구매만 있는 칸(R 전에 보고 R 안에 산 고객군)은 `uniqueViewers` 0·`uniqueBuyers` ≥ 1·`rate` `null`이다.

### 고객군 기준: 이벤트 행 (초안 1·4절)
- 이벤트 행의 `ageGroup`·`gender`(기록 시점 프로필)를 쓴다. `consumer` 표와 조인하지 않는다(탈퇴한 소비자도 센다).
- 기간 중 프로필이 바뀐 소비자는 행마다 값이 달라 두 고객군에 모두 셀 수 있다(초안 4절이 허용). 이때 그 축의 `uniqueViewers` 합은 `core.uniqueViewers`보다 클 수 있다. 프로필이 바뀌지 않으면 각 축의 합은 `core`와 같다.

### 칸과 순서 (초안 4절)
- 연령대 5칸: 10대·20대·30대·40대·50대+ (공통 ADR-027, V4).
- 성별 2칸: 여·남.
- 연령대×성별 10칸: **연령대 우선**으로 10대·여, 10대·남, 20대·여, 20대·남, …, 50대+·여, 50대+·남. 이름은 `{연령대}·{성별}`, 가운데 점은 U+00B7(MIDDLE DOT)이다.
- 순서는 enum(`AgeGroup`·`Gender`) 선언 순서로 정한다. DB 정렬에 기대지 않는다.
- 데이터가 있으면 조회자 0인 칸도 빼지 않는다: `uniqueViewers` 0, `rate` `null`. 화면 칸 수가 늘 같다.
- 연령대×성별보다 잘게 나누지 않고, 소비자 ID·닉네임 같은 개인 값은 응답에 넣지 않는다(BR-005, ADR-016).

### 데이터 없음 (초안 5.3절)
- R 안에 `product_view`·`virtual_purchase`가 모두 0건이거나(ROC-135와 같은 판정) 운영 기간과 겹치지 않으면 `segments`는 `{ "ageGroup": [], "gender": [], "ageGroupGender": [] }`다. 객체 모양은 그대로 두고 세 배열만 비운다.
- 이때 고객군 SQL을 부르지 않는다(추이와 같은 방식).

### 넣지 않은 것
- `smallSample`(고유 조회자 30명 미만): ROC-137(다른 담당자) 범위다. 기준값 설정과 상품 전체·추이 칸·고객군에 함께 적용하는 일이라 그 작업에서 한 번에 더한다. 그래서 TC-DASH-009("…소표본이다")는 `@todo`로 남겼다. 연결 코드는 썼고, `smallSample` 키가 없으면 실패한다. → ROC-137에서 고객군 칸에 `smallSample`을 더하고 TC-DASH-009 `@todo`를 지웠다([`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md)).
- ADR-029 판정(상대 반응, 윌슨 구간, 핵심 타깃): ROC-138 범위다.

### 계산 위치와 성능 (NFR-010, 3초)
- SQL 한 번으로 세 축을 센다(`ProductMetricsQuery.countSegments`): `group by grouping sets (("ageGroup", gender), ("ageGroup"), (gender))`, 축은 `grouping("ageGroup", gender)` 값(0 교차, 1 연령대, 2 성별)으로 구분한다. 이벤트 행을 앱으로 읽어 오지 않는다.
- 조건은 core와 같아(상품 같음, 이벤트 종류 두 개, 발생 시각 범위) V1 인덱스 `("productId","eventType","occurredAt")`를 탄다. `ProductMetricsQueryTests`가 실행 계획에서 인덱스 사용·순차 탐색 없음을 확인한다.
- 0 칸 채우기·순서·교차 이름은 서비스(`SegmentCells`)가 한다. 같은 칸이 두 번 오거나, DB에 enum에 없는 값이 있으면 숨기지 않고 오류로 끝낸다.
- core·trend·segments 쿼리는 한 트랜잭션에서 `REPEATABLE READ`(읽기 전용)로 실행해 같은 스냅샷을 본다.

## 고려한 대안
- `consumer` 표와 조인해 현재 프로필로 나눔: 탈퇴·프로필 변경 뒤 숫자가 바뀌고 조인 비용이 든다. 초안 1절대로 이벤트 행 값을 썼다.
- 조회자 0인 칸을 뺌: 화면 칸 수가 상품마다 달라진다. 초안 4절대로 고정 칸을 내보냈다.
- 데이터 없음이면 `segments: []`(초안 5.3절 문구 "빈 배열")이나 `null`: 응답 모양이 데이터 유무에 따라 바뀌어 화면이 분기해야 한다. 객체는 유지하고 세 배열만 비웠다.
- 교차를 성별 우선(10대·여, 20대·여, …): 연령대 축과 같은 순서로 읽히도록 연령대 우선을 골랐다.
- 축마다 쿼리 세 번: 표를 세 번 읽는다. `grouping sets` 한 번으로 줄였다.
- 순서를 SQL `order by`로: enum 순서와 문자열 정렬(10대 < 20대 < … < 50대+, 남 < 여)이 달라 enum 순서로 놓았다.

## 영향
- 바뀌는 것: `dashboard`의 `ProductMetricsResponse`(`segments`, `Segments`, `SegmentPoint`), `ProductMetricsQuery`(`countSegments`, `SegmentCounts`), `ProductMetricsService`(고객군 연결, 데이터 없음이면 생략), 새 `SegmentCells`. 테스트: 새 `ProductSegmentsApiTests`·`SegmentCellsTests`, `ProductMetricsServiceTests`(고객군 SQL 호출 여부), `ProductMetricsQueryTests`(고객군 계획), `ProductMetricsApiTests`·`ProductTrendApiTests`(응답 키에 `segments`), `MetricsTestData`(소비자 연령대·성별 지정, 이벤트 행은 넣는 순간의 소비자 프로필에서 채움, `changeProfile`), `bdd/DashboardSteps`(TC-DASH-004 고객군 빈 객체 확인, TC-DASH-009 연결 코드). TC-DASH-004 "고유 조회자가 0명이면…" 시나리오의 `@todo` 제거. README.
- 바꾸지 않은 것: 마이그레이션, 기간 해석·확인 순서·오류 코드, `core`·`trend`.
- frontend: `segments` 세 배열이 비어 있으면 데이터 없음이다. 데이터가 있으면 칸 수는 늘 5·2·10이고 순서가 고정이다. `rate` `null`은 "조회자 없음"(`-`)이다. 소표본 표시는 ROC-137 이후 `smallSample`로 한다.
- 수정해야 할 문서: 백엔드 API 명세서 §10(`segments` 모양·산식·칸·데이터 없음), §4(연령대 6구간 → 5구간). `2026-10-29-confluence-spec-gaps.md`에 한 줄 추가했다.
- 후속 작업: ROC-137(`smallSample` — 고객군 칸에도 적용, TC-DASH-009 `@todo` 제거), ROC-138(판정·AI 입력).

## 확인 필요
- 지표 정의 초안(ai PR #57)은 병합 전이다. 4절의 칸·순서·데이터 없음 모양이 바뀌면 이 API와 테스트를 맞춘다.
- Confluence(요구사항정의서·API 명세서 §4)는 연령대 6구간 표기다. 5구간(ADR-027) 반영은 문서 담당 확인이 필요하다.
- 고유 조회자 1~2명인 칸(예: 연령대×성별 한 칸에 1명)은 기업이 개인을 짐작할 위험이 있지만, 문서에 최소 인원·가림 규칙이 없다. 이번에는 값을 그대로 준다. 소표본 표시(ROC-137)와 별개로 가림 규칙이 필요한지 기획·개인정보 담당 확인이 필요하다.
- 3초 응답(NFR-010)은 인덱스 사용만 테스트로 확인했고, 실제 규모의 부하 측정은 하지 않았다.
