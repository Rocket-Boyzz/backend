# AI 입력에 같은 카테고리 다른 테스트 상품 평균 두 키를 넣는다: 전환율(%)과 고유 조회자 수, 값이 없으면 키를 뺀다

- 상태: 확정 (저장소 구현 결정. 공통 ADR-060은 아직 제안이다. 이 ADR은 ADR-060 결정 3을 코드에 옮기면서 값이 일부만 없을 때의 처리와 키 위치를 정했다)
- 날짜: 2026-11-09
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-235(이 작업), ROC-236(ai, 입력 명세 이름 반영과 프롬프트 해석 규칙), 공통 ADR-060([ADR 2026-11-09](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/13369345), 제안, ADR-050 결정 9 일부 대체)·ADR-057 결정 5(95% 구간은 AI 입력에 넣지 않음)·ADR-053(인사이트 결과 같은 날 재사용), 이 저장소 ADR [2026-11-04-insight-input.md](2026-11-04-insight-input.md)·[2026-11-04-dashboard-category-baseline.md](2026-11-04-dashboard-category-baseline.md)·[2026-11-05-category-baseline-interval.md](2026-11-05-category-baseline-interval.md), ai `docs/api/insight-input.md` 4·5절

## 배경
ROC-199는 AI 입력에 카테고리 비교 지표 2개(`같은 카테고리 기존 상품 평균 가상 구매 전환율(%)`, `기존 상품 대비 상대 반응(배)`)만 넣고, 다른 기업 테스트 상품 평균은 "ai 명세에 없다"는 이유로 넣지 않았다. 대시보드는 같은 값을 `proposed.categoryBaseline.testProducts`로 이미 보여 주므로, 화면에는 있는 비교가 AI 리포트에는 없었다. 공통 ADR-060(2026-11-09, 제안)이 이 부분을 바꿔 AI 입력에도 넣기로 했다(ADR-050 결정 9의 해당 부분 대체).

## 결정
1. `input.metrics`에 두 키를 더한다. 이름은 ADR-060 결정 3 글자 그대로다(InsightMetricNames에 상수로 둔다).
   - `같은 카테고리 다른 테스트 상품 평균 가상 구매 전환율(%)` = `categoryBaseline.testProducts.conversionRate` × 100. 비율 규칙은 기존과 같다(다시 반올림하지 않는다, `0.239` → `23.9`).
   - `같은 카테고리 다른 테스트 상품 평균 고유 조회자 수` = `categoryBaseline.testProducts.uniqueViewers` 그대로(정수).
2. **`testProducts`가 `null`이면(다른 기업 2곳 미만) 두 키 모두 넣지 않는다.** `categoryBaseline` 자체가 `null`이면 이 두 키도 없다(기존 카테고리 비교 키와 같다).
3. **`testProducts`가 있고 `conversionRate`만 `null`이면** 전환율 키는 빼고 조회자 수 키는 넣는다(값이 0이어도 넣는다). ai 명세 5절의 "값이 없는 지표는 키를 넣지 않는다, 개수 0은 그대로 넣는다"를 따른 것이다. 기존 `putPercent` 방식과 같다. 지금 계산으로는 `testProducts`가 있으면 조회자 합이 0보다 커서 이 경우는 코드 방어일 뿐이다.
4. **키 위치**: 기존 카테고리 비교 키 2개 바로 뒤, 전환율 → 조회자 수 순서다.
5. 바꾸지 않는 것: 95% 구간(`testProducts.conversionInterval`)과 `smallSample`은 계속 넣지 않는다(ADR-057 결정 5 유지). 판정 카드(`judgements`)와 `smallSampleGroups`(고객군 칸 전용), 다른 기존 키는 그대로다. `categoryName`·`testProducts` 객체 자체도 입력에 없다.

## 고려한 대안
- **`testProducts`가 있어도 전환율이 `null`이면 두 키 모두 빼기**: 조회자 수 0은 "다른 기업 테스트 상품에 조회자가 없다"는 사실이라 개수 0은 넣는다는 명세 규칙과 맞지 않는다.
- **95% 구간과 소표본 여부도 함께 넣기**: ADR-057 결정 5가 구간을 넣지 않기로 했고, 판정은 서버가 이미 했다(AI는 계산하지 않는다).
- **`smallSampleGroups`에 테스트 상품 평균 소표본을 넣기**: 이 목록은 고객군 칸 이름 전용이고 ai 명세도 `segments` 칸만 정의한다.
- **새 이름을 짓거나 ai 명세 확정까지 미루기**: 이름은 사용자 결정으로 ADR-060 글자 그대로 쓴다. 명세가 다른 이름으로 확정되면 상수 두 개만 바꾸면 된다.

## 영향
- 바뀌는 것
  - AI 요청 본문 `input.metrics`에 지표 키 0~2개가 늘어난다(다른 기업 2곳 이상일 때만). 기존 키와 값, 순서는 그대로다.
  - 코드: `insight/service/InsightMetricNames`(상수 2개), `insight/service/AiInsightInputMapper`(`addOverall`).
  - 지표 SQL·대시보드 응답·DB 스키마는 바꾸지 않았다(마이그레이션 없음). 이미 계산된 `testProducts` 값을 옮길 뿐이라 응답 시간(3초)에 영향이 없다고 본다(측정하지 않음).
- 문서: README(인사이트 입력 절의 "테스트 상품 평균은 넣지 않습니다" 문장), [2026-11-04-insight-input.md](2026-11-04-insight-input.md)·[2026-11-04-dashboard-category-baseline.md](2026-11-04-dashboard-category-baseline.md)의 상태 줄(일부 대체됨 표시).
- 테스트
  - `AiInsightInputMapperTests`: 전환율 × 100(`0.239` → `23.9`, `0.15` → `15`)과 조회자 수 그대로, 기존 키 바로 뒤 순서, `testProducts` null이면 두 키 없음, 전환율만 null이면 조회자 수만 있음(0 포함), 구간·소표본이 입력에 없음, 정수 값에 지수 표기 없음.
  - `InsightInputApiTests`: DB까지 거친 장면에서 다른 기업 3곳(조회자 67명, 구매자 15명)일 때 대시보드 `testProducts`(`0.224`, `67`)와 같은 값이 `22.4`, `67`로 들어가는지, 한 기업 상품 둘뿐이면 두 키가 없는지.
- TC 시나리오 없음: ROC-235 — 같은 카테고리 다른 기업 테스트 상품이 2곳 이상이면 AI 입력의 다른 테스트 상품 평균 전환율(%)·고유 조회자 수가 대시보드 `testProducts` 값과 같고, 2곳 미만이면 두 키가 없다.
- 수정해야 할 문서(다른 사람 문서라 목록만)
  - ai `docs/api/insight-input.md` 4절: 새 이름 2종과 5절 규칙(ROC-236)
  - 공통 ADR-060: 값이 일부 없을 때의 처리(위 결정 3)와 키 위치(결정 4) 반영

## 확인 필요
- **지표 이름은 ai 명세(ROC-236)에서 확정되면 `InsightMetricNames` 상수만 맞춘다.** 지금은 ADR-060에 적힌 이름을 그대로 쓴다. ai가 이름을 바꾸면 이 저장소 이름도 같은 날 맞춰야 한다(AI 서버는 모르는 이름을 어떻게 다루는지 ai 쪽 확인).
- **ai 프롬프트 해석 규칙(ADR-060 결정 4)은 ROC-236이다.** 이 변경의 병합 시점은 ROC-236과 맞춘다(먼저 병합되면 AI는 새 키를 아직 읽지 못할 수 있다. 모르는 지표는 무시되는지는 ai 쪽 확인).
- **ADR-053(같은 날 재사용)**: 반영 전에 저장된 같은 날(KST) 결과는 이전 입력(두 키 없음)으로 만든 결과가 그대로 재사용된다. 새 입력으로 다시 만들지 않는다.
- ADR-060이 아직 제안이다. 팀이 결정 3을 바꾸면 이 ADR과 상수를 맞춘다.
