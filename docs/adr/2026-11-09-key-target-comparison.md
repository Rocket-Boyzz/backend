# 고객군 비교값: 전체 대비 배수, 핵심 타깃 전환율 순 정렬, 1·2위 차이와 근소 판정을 backend가 한 번 계산한다

- 상태: 확정 (저장소 구현 결정. 공통 ADR-058은 아직 제안이고, 이 ADR은 ADR-058이 구현 때 정하라고 남긴 필드 이름·코드 값·AI 입력 위치를 정했다)
- 날짜: 2026-11-09
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-212(이 작업), ROC-218(ai, 판정 코드를 받아 반영), ROC-138([2026-11-03-dashboard-judgements.md](2026-11-03-dashboard-judgements.md))·ROC-187([2026-11-04-insight-input.md](2026-11-04-insight-input.md))·ROC-199([2026-11-04-dashboard-category-baseline.md](2026-11-04-dashboard-category-baseline.md)), 공통 ADR-058([Confluence ADR 2026-11-09](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/13369345), 제안)·ADR-029(판정 규칙)·ADR-030(AI 입력)·ADR-053(인사이트 결과 같은 날 재사용), ai `docs/api/insight-input.md` 4절

## 배경
AI 인사이트가 "20대·여가 전체보다 몇 배 반응했는지", "핵심 타깃 1위와 2위가 얼마나 비슷한지"를 말하려면 backend가 그 값을 계산해 줘야 한다(AI는 계산하지 않는다, CLAUDE.md). 지금까지 대시보드 응답과 AI 입력은 고객군 전환율만 있고, 핵심 타깃 후보(`keyTargetGroups`)는 연령대 → 성별 → 교차 순서일 뿐 순위가 없었다. 공통 ADR-058(2026-11-09, 제안)이 값의 정의·반올림·기준을 정했고, 필드 이름·코드 값·AI 입력 위치는 구현 때 정하도록 남겼다. 이 ADR은 ADR-058을 backend에 옮기면서 정한 최종 이름과 규칙을 기록한다.

## 결정

### 1. 공통 ADR-058에서 온 규칙
1. **합친 전환율은 만들지 않는다.** 연령대 합계·성별 합계는 기존 단독 칸과 같은 값이다.
2. **backend가 대시보드 계산 안에서 한 번 계산한다**(`proposed`). 대시보드 응답과 AI `input.metrics`가 같은 값을 쓰고, 저장하지 않는다.
3. **전체 대비 배수**: 고객군 전환율 ÷ 상품 전체 전환율, **세 축 17칸 모두**(연령대 5, 성별 2, 교차 10).
   - 반올림 전 정확한 분수 (고객군 구매자 × 전체 조회자) ÷ (고객군 조회자 × 전체 구매자)를 소수 둘째 자리 HALF_UP 한 번만 반올림한다(끝 0 제거). 기존 `CategoryBaselineRule.ratio`·`ConversionRate.times`를 그대로 쓴다. 보이는 전환율(소수 셋째 자리)로 나누지 않는다.
   - 고객군 조회자가 0명이거나, 전체 전환율이 없거나(전체 조회자 0명) 0(전체 구매자 0명)이면 값이 없다. 고객군 구매자가 0명이면 값은 0이다(없는 것이 아니다).
   - 소표본 칸·소표본 상품이어도 값은 싣는다(판정만 보류한다).
4. **`keyTargetGroups`는 전환율 높은 순**이다. 같으면 지금 순서(연령대 → 성별 → 교차, 한 축 안은 칸 순서)를 지킨다(안정 정렬). 대시보드 응답, AI 입력, 핵심 타깃 카드 `basis`가 같은 순서를 쓴다.
5. **1·2위는 `keyTargetGroups` 전체(축을 가리지 않음)에서** 고른다.
6. **1·2위 차이** = 1위 전환율 − 2위 전환율, **화면에 보이는 값(소수 셋째 자리)끼리** 뺀다. 재반올림 없음. 후보가 2개 미만이면 없다.
7. **근소 판정은 backend가 하고 AI는 코드만 읽는다.** 기준 1%p: 차이 < 1%p 근소, ≥ 1%p 차이 있음. 비교는 보이는 값끼리 한다. 동률(차이 0)은 근소이고 따로 코드를 두지 않는다. 판정 결과와 기준(1%p)을 핵심 타깃 카드 `basis` 문장에 넣는다. `basis`의 숫자는 `metrics`에 있는 값이거나 설정 기준값이어야 한다(ai#67 6절).

### 2. 사용자 결정 (2026-11-09, 문주현, "구현 때 정할 것")
1. **배수 위치**: `proposed` 아래 별도 목록 `proposed.segmentRatios: [{ group, ratio }]`. `segmentIntervals`와 같은 모양이다. 17칸을 연령대 → 성별 → 교차 순서(`segments` 칸 순서)로 모두 싣고, 값이 없으면 칸은 남기고 `ratio: null`이다(`segmentIntervals`가 0명 칸을 `null`로 남기는 규칙과 같다). `segments`(`SegmentPoint`)는 바꾸지 않는다.
2. **근소 코드**: 기존 핵심 타깃 카드 코드(`insufficient`·`none`·`candidates`)는 그대로 두고 **별도 필드**를 둔다.
   - 대시보드 `proposed.keyTargetGap: { first, second, diff, code }`. `first`·`second`는 앞말 없는 후보 이름, `diff`는 1위 − 2위(0~1 비율, 보이는 두 값의 정확한 뺄셈), `code`는 `close` | `distinct`. 후보가 2개 미만이면 `null`이고 키는 남는다(`categoryBaseline` 규칙).
   - AI 입력은 새 최상위 `input.keyTargetGap: { code }`다. 차이 값은 `metrics`의 `핵심 타깃 1·2위 전환율 차이(%p)`(대시보드 `diff` × 100)에 넣는다. 후보가 2개 미만이면 둘 다 넣지 않는다(키 생략).
   - 기준은 새 설정 `rocket.dashboard.key-target-close-gap=0.01`(비율, 1%p)이다.
3. **정렬·동률**: 보이는 값(`rate`, 소수 셋째 자리)을 쓴다. 차이·근소 판정과 같은 값이다.
4. **근소 기준 설정의 허용 범위**: `rocket.dashboard.key-target-close-gap`은 **0 초과 1 이하**만 받는다. 범위 밖이면 서버가 기동하지 않는다(기존 `key-target-lift`·`price-check-diff-rate`와 같은 생성자 검증). ADR-058과 명세에는 범위가 없어 구현 때 정했고, 2026-11-09 문주현이 확인해 ADR에 남기기로 했다.
   - 0 이하를 막는 이유: 기준이 0이면 차이 0(동률)도 "0 미만"이 아니라 `distinct`가 되어, ADR-058의 "동률은 근소"를 지킬 수 없다.
   - 1 초과를 막는 이유: 차이는 두 전환율(0~1)의 차라 1을 넘을 수 없다. 기준이 1을 넘으면 모든 경우가 `close`가 되어 판정이 뜻을 잃는다.
   - 값을 바꿀 때(팀이 1%p를 다른 값으로 정할 때)는 이 범위 안에서 설정만 고치면 되고, 카드 `basis`의 기준 숫자도 설정값을 따라 바뀐다(`0.015`면 `1.5%p`).

### 3. 최종 필드·코드·이름
| 위치 | 이름 | 내용 |
|---|---|---|
| 대시보드 | `proposed.segmentRatios[]` | `{ group, ratio }`. 17칸, `ratio`는 배(소수 둘째 자리) 또는 `null`. `segments`가 비면 빈 배열 |
| 대시보드 | `proposed.keyTargetGroups[]` | 전환율 높은 순(같으면 연령대 → 성별 → 교차). 이름은 앞말 없음 |
| 대시보드 | `proposed.keyTargetGap` | `{ first, second, diff, code }` 또는 `null` |
| 대시보드 | `keyTargetGap.code` | `close`(차이 < 기준, 동률 포함) / `distinct`(차이 ≥ 기준) |
| 대시보드 | `judgements[3].basis`(핵심 타깃, `candidates`) | 후보가 2개 이상이면 끝에 1·2위 결과 문장을 덧붙인다(아래) |
| AI 입력 | `input.metrics["{앞말} 전체 대비 배수(배)"]` | 예: `연령대 20대 전체 대비 배수(배)`, `성별 여 …`, `연령대·성별 20대·여 …`. 값은 `ratio` 그대로(× 100 하지 않음). 값이 없는 칸은 키 생략. 그 칸의 전환율·구간 바로 뒤에 놓는다 |
| AI 입력 | `input.metrics["핵심 타깃 1·2위 전환율 차이(%p)"]` | `diff` × 100. 마지막 고객군 지표 뒤에 놓는다. 후보 2개 미만이면 키 생략 |
| AI 입력 | `input.keyTargetGap` | `{ code }`. 후보 2개 미만이면 키 생략 |
| AI 입력 | `input.keyTargetGroups[]` | 대시보드 순서 그대로, 앞말 붙임 |
| 설정 | `rocket.dashboard.key-target-close-gap` | 0.01. 0 초과 1 이하가 아니면 기동하지 않는다 |

이름은 기존 규칙(`배수 = (배)`, 앞말 `연령대`·`성별`·`연령대·성별`)과 ADR-058 문안을 그대로 썼고 바꾼 것이 없다. `ratio`는 `categoryBaseline.ratio`와, `diff`는 `pricePosition.diffRate`와 같은 계열의 이름이다. `keyTargetGap`은 기존 `keyTargetGroups`와 짝이 되게 지었다.

핵심 타깃 카드 문장(`candidates`, 후보 2개 이상):
- 차이 < 기준: `… 보다 높습니다. 상위 두 후보의 전환율 차이가 기준 1%p 미만이라 근소합니다.`
- 차이 ≥ 기준: `… 보다 높습니다. 상위 두 후보의 전환율 차이가 기준 1%p 이상이라 차이가 있습니다.`
- 기준 숫자는 설정값에서 만든다(`0.015`면 `1.5%p`). 후보가 1개면 앞 문장만 있다. `insufficient`·`none` 카드는 그대로다.

### 4. 구현
| 클래스 | 역할 |
|---|---|
| `dashboard/service/KeyTargetComparison` | 배수 계산(`ratio`), 후보 정렬(`rank`), 1·2위 차이·판정(`gap`), 설정 검증(0 초과 1 이하) |
| `dashboard/service/ProposedMetricsBuilder` | 후보를 전환율 순으로 모아 `keyTargetGroups`·`keyTargetGap`·`segmentRatios`를 채움. 생성자에 `rocket.dashboard.key-target-close-gap` 추가 |
| `dashboard/service/JudgementLabels` | `targetCandidatesBasis`에 1·2위 결과·기준 문장 추가 |
| `dashboard/dto/ProductMetricsResponse` | `SegmentRatio`·`KeyTargetGap` 추가, `Proposed`에 `segmentRatios`·`keyTargetGap` 추가 |
| `insight/service/InsightMetricNames`·`AiInsightInputMapper`·`insight/dto/AiInsightInput` | 지표 이름 2종, 배수·차이 변환, `keyTargetGap`(값이 없으면 JSON 키 생략: `@JsonInclude(NON_NULL)`) |

`KeyTargetRule`(후보 판정)은 바꾸지 않았다. 후보 여부는 이전처럼 반올림 전 값으로 정하고, 후보끼리의 순위·차이·근소 판정만 보이는 값으로 한다.

### 5. 예 (장면: 20대·여 60명 중 6명, 30대·여 40명 중 24명, 20대·남 30명 중 3명, 30대·남 10명 중 0명 구매, 10대·남 5명 구매 없음. 전체 145명 중 33명. 일부만 적었다)
대시보드 `proposed`:
```json
{
  "segmentRatios": [
    { "group": "10대", "ratio": 0 },
    { "group": "20대", "ratio": 0.44 },
    { "group": "30대", "ratio": 2.11 },
    { "group": "40대", "ratio": null },
    "...",
    { "group": "30대·여", "ratio": 2.64 },
    { "group": "30대·남", "ratio": 0 }
  ],
  "keyTargetGroups": ["30대·여", "30대"],
  "keyTargetGap": { "first": "30대·여", "second": "30대", "diff": 0.12, "code": "distinct" }
}
```
핵심 타깃 카드 `basis`: `30대·여, 30대: 조회자 30명 이상, 전체 전환율 대비 1.2배 이상, 95% 구간 하한이 전체 전환율(22.8%)보다 높습니다. 상위 두 후보의 전환율 차이가 기준 1%p 이상이라 차이가 있습니다.`

AI 입력 `input`:
```json
{
  "metrics": {
    "연령대 30대 가상 구매 전환율(%)": 48,
    "연령대 30대 전체 대비 배수(배)": 2.11,
    "...": "...",
    "연령대·성별 30대·여 가상 구매 전환율(%)": 60,
    "연령대·성별 30대·여 전체 대비 배수(배)": 2.64,
    "...": "...",
    "핵심 타깃 1·2위 전환율 차이(%p)": 12
  },
  "keyTargetGroups": ["연령대·성별 30대·여", "연령대 30대"],
  "keyTargetGap": { "code": "distinct" }
}
```
(`...` 줄은 생략 표시이고 실제 본문에는 없다. 배수·차이·전환율 값은 손계산으로 확인한 값이다: 30대 24 × 145 ÷ (50 × 33) = 2.109 → 2.11, 30대·여 24 × 145 ÷ (40 × 33) = 2.636 → 2.64, 차이 0.6 − 0.48 = 0.12.)

후보가 2개 미만이면 대시보드는 `"keyTargetGap": null`, AI 입력에는 `keyTargetGap`과 `핵심 타깃 1·2위 전환율 차이(%p)` 키가 없다.

## 고려한 대안
- **합친 전환율을 새로 만들기**(ADR-058 1): 연령대·성별 합계는 기존 단독 칸과 같은 값이라 뜻이 겹친다.
- **배수를 보이는 전환율로 계산**: 반올림이 두 번 들어가 `1/3 ÷ 1/6`이 2가 아니라 1.99가 된다. 기존 `기존 상품 대비 상대 반응(배)`와 같이 정확한 분수 한 번 반올림을 쓴다(`KeyTargetComparisonTests`).
- **차이를 반올림 전 값으로 계산**: 화면의 두 전환율을 뺀 값과 어긋난다(예: 0.550과 0.540으로 보이는데 반올림 전 차이는 0.0092라 근소로 나온다). 사용자 결정으로 보이는 값끼리 뺀다(`gapUsesDisplayedRates`).
- **근소 코드를 기존 카드 코드에 섞기**(`candidates_close` 등): 기존 코드(`insufficient`·`none`·`candidates`)를 쓰는 화면·테스트·AI가 깨질 수 있어 별도 필드로 두었다.
- **배수를 `segments`(`SegmentPoint`)에 넣기**: 고객군 칸의 필드가 늘고 FE 타입이 바뀐다. `segmentIntervals`처럼 별도 목록으로 두었다.
- **동률에 별도 코드(`tie`)**: ADR-058이 동률을 차이 0, 근소로 정했다.
- **1·2위를 축 안에서만 고르기**: ADR-058이 축을 가리지 않기로 했다.

## 영향
- 바뀌는 것
  - `GET .../metrics` 응답 `proposed`에 `segmentRatios`·`keyTargetGap` 두 키가 늘고, `keyTargetGroups` 순서가 바뀐다(이전에는 연령대 → 성별 → 교차, 이제 전환율 높은 순). 핵심 타깃 카드 `basis`는 후보가 2개 이상이면 문장이 길어진다.
  - AI 요청 본문 `input`에 지표 키(`… 전체 대비 배수(배)` 최대 17개, `핵심 타깃 1·2위 전환율 차이(%p)` 0~1개)와 최상위 `keyTargetGap`(0~1개)이 늘고, `keyTargetGroups` 순서가 바뀐다. 기존 지표는 그대로다.
  - 새 설정 `rocket.dashboard.key-target-close-gap`(application.properties).
  - 지표 SQL은 바꾸지 않았다. 이미 센 값으로만 계산해 응답 시간(3초)에 미치는 영향은 없다고 본다(측정하지 않음).
- 바꾸지 않은 것: `KeyTargetRule`(후보 판정), `segments`, 기존 판정 코드, DB 스키마(마이그레이션 없음), `.feature`.
- AI 결과 재사용(공통 ADR-053): 변경 없다. 배포일에 이미 저장된 인사이트 완료 결과는 그날(KST) 안에는 예전 규칙으로 만든 결과가 그대로 재사용된다(새 입력으로 다시 만들지 않는다).
- 문서: README(§metrics, 인사이트 `input`), [2026-10-29-confluence-spec-gaps.md](2026-10-29-confluence-spec-gaps.md), [2026-11-04-insight-input.md](2026-11-04-insight-input.md), [2026-11-03-dashboard-judgements.md](2026-11-03-dashboard-judgements.md)에 반영했다.
- 테스트
  - `KeyTargetComparisonTests`: 배수 손계산(정확한 분수, 반올림 경계 1.005 → 1.01 / 1.0045 → 1), 정렬(동률은 들어온 순서), 차이(0.542 − 0.541 근소, 정확히 0.010 차이 있음, 동률, 1·2위만 비교), 후보 0·1개, 설정 검증.
  - `ProposedMetricsBuilderTests`: 17칸 배수와 `null`, 정렬(축을 가리지 않음), 차이·코드·문장, 보이는 값 기준, 0·1개, 소표본, 설정.
  - `AiInsightInputMapperTests`: 이름·위치·키 생략·지수 표기 없음.
  - `ProductJudgementsApiTests`·`InsightInputApiTests`: DB까지 거친 응답. 같은 상품·기간의 대시보드 `segmentRatios`·`keyTargetGap`·`keyTargetGroups` 순서와 AI `input`의 값이 같은지 대시보드 JSON에서 이름 규칙대로 펼친 기대값으로 비교(기대값은 매퍼를 거치지 않고 만든다).
- TC 시나리오 없음: ROC-212 — 고객군 전체 대비 배수 17칸, 핵심 타깃 전환율 순 정렬, 1·2위 차이와 근소 판정이 대시보드 응답과 AI 입력에서 같은 값이다.
- 수정해야 할 문서(다른 사람 문서라 목록만)
  - 백엔드 API 명세서 §10 `proposed`: `segmentRatios`·`keyTargetGap`·`keyTargetGroups` 순서, `basis` 문장
  - ai `docs/api/insight-input.md` 3·4절: `input.keyTargetGap`, 지표 이름 2종, `(%p)` 단위
  - 공통 ADR-058: 구현 때 정한 필드·코드 값·설정 이름(이 ADR) 반영
  - Jira ROC-212 본문

## 확인 필요
- **ai 쪽 변경**(ROC-218 등, ai 저장소는 이 작업에서 고치지 않았다)
  - 입력 명세 4절에 새 이름 2종(`{앞말} 전체 대비 배수(배)`, `핵심 타깃 1·2위 전환율 차이(%p)`)과 3절 `input.keyTargetGap`을 넣는다.
  - 수치 검사가 단위 `(%p)`를 알아보게 한다(지금 명세는 `(%)`·`(원)`·`(배)`만 있다).
  - 입력 모델(`InsightRequest.input`)이 `keyTargetGap`을 받게 한다(모르는 필드는 무시되는 설정이면 보내도 안전하지만 값은 쓰이지 않는다).
  - 프롬프트(ROC-218)가 판정 코드(`close`·`distinct`)를 읽어 서술하게 한다.
  - 핵심 타깃 카드 `basis`에는 순위 숫자가 없다(`상위 두 후보의 전환율 차이가 기준 1%p …`, 숫자는 설정 기준값뿐). 순위 글자 `1·2위`는 지표 이름 `핵심 타깃 1·2위 전환율 차이(%p)`에만 있고(ADR-058 문안), ai는 이름의 숫자를 보지 않는다(ai insight-input.md 6절).
  - 소표본 고객군(조회자 30명 미만)의 배수도 `metrics`에 들어간다. AI가 `smallSampleGroups`를 보고 소표본 칸의 배수를 근거로 쓰지 않게 해야 한다.
- **프론트(강태훈)에 알림**: `proposed.segmentRatios`·`proposed.keyTargetGap` 추가, `keyTargetGroups` 순서가 전환율 순으로 바뀐 것(화면이 이전 순서에 기대는지 확인), 핵심 타깃 카드 `basis` 문장 변경. 화면이 후보를 따로 정렬하고 있다면 이 순서와 같은지(같은 값 안의 순서는 연령대 → 성별 → 교차).
- **백엔드 API 명세서 §10** 갱신(위 영향).
- **ADR-058의 기본값 3개가 팀 확인 전이다**: 동률일 때 순서(연령대 → 성별 → 교차), 배수 계산 방식(반올림 전 분수 한 번 반올림), 동률은 근소. 팀이 바꾸면 `KeyTargetComparison`과 테스트의 손계산 값이 바뀐다.
- **ADR-053(같은 날 재사용)**: 배포일에 저장된 결과는 그날 예전 규칙으로 재사용된다. 배포 직후 새 규칙으로 보고 싶으면 `aiInsight` 해당 행을 지우는 운영 절차가 필요한지 정해야 한다(지금은 하지 않음).
- **Jira ROC-212 본문**이 이번 결정(ADR-058과 이 ADR)과 어긋나 있어 고쳐야 한다. 이 작업에서는 Jira를 고치지 않았다.
- **근소 기준 1%p**와 설정 이름은 ADR-058 제안값이다. 팀 확인 전이라 설정으로 두었다.
