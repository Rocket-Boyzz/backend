# AI 인사이트 입력(input): backend가 대시보드 계산을 접수마다 한 번 하고 AI 요청 본문에 담아 보낸다(push)

- 상태: 확정(공통 ADR-030은 아직 제안, AI 서버 API 명세서 §6·§8과 백엔드 API 명세서 §11은 아직 pull로 적혀 있음, 아래 「확인 필요」). 일부 대체됨(→ [2026-11-09-insight-input-test-products.md](2026-11-09-insight-input-test-products.md)): 테스트 상품 평균 AI 입력
- 날짜: 2026-11-04
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-187(이 작업), ROC-186(인사이트 접수·작업 조회, `2026-11-04-insight-jobs.md`)·ROC-185(AI 서버 호출 클라이언트), ROC-94(ai 쪽 `input` 받기, 조승현 2026-11-04 댓글: push 확정, 11/6까지 `input` 수용), ROC-138(대시보드 서버 판정, `2026-11-03-dashboard-judgements.md`), ROC-161(카테고리 비교 범위) · ai#67 확정 명세 `docs/api/insight-input.md`(ai develop) · 공통 ADR-016(전환율·소표본)·ADR-029(판정 규칙, 제안)·ADR-030(AI 입력 변환, 제안)·ADR-040(인사이트 접수·주 단위, 제안), Confluence AI 서버 API 명세서 §6·§8, 백엔드 API 명세서 §11

## 배경
인사이트 접수(ROC-186)는 AI에 `{ productId, from, to, unit: "week" }`만 보냈다. AI 서버가 리포트를 쓰려면 대시보드와 같은 집계·서버 판정이 필요한데, 전달 방식이 미정이었다(AI가 backend를 부르는 pull, 또는 backend가 요청 본문에 담는 push). ai#67이 push로 확정했고(ROC-94 댓글), 이 작업(ROC-187)은 backend 쪽이다: 대시보드 지표 계산으로 AI 입력 `input`을 만들어 접수 본문에 싣는다.

## 결정

### 사용자 결정 (2026-11-04, 문주현)
1. **지금 `input`을 보낸다.** ai develop의 `InsightRequest`에는 아직 `input`이 없지만 Pydantic 기본 설정은 모르는 필드를 무시하므로 안전하다. ai는 11/6(ROC-94)에 받는다. 그때까지 backend는 AI가 아직 쓰지 않는 필드를 보내게 된다(허용).
2. **한 번 계산해 둘 다 쓴다.** `InsightService`는 기존 확인(역할 → 상품 → 소유 → 기간)을 그대로 두고, 그 뒤 대시보드와 같은 계산 `ProductMetricsService.metrics(account, productId, from, to, "week")`를 **한 번** 부른다(REPEATABLE READ 읽기 트랜잭션 하나). 이 계산 안에서 기간 전체 core 쿼리는 한 번이고, 2026-11-04 ROC-138 후속(`previous.viewRate`)부터 직전 칸의 노출 집계를 위한 core 쿼리가 칸 범위로 한 번 더 돈다(`InsightInputApiTests.computesMetricsOncePerSubmit`가 두 호출의 범위를 확인). `previous`는 AI 입력에 넣지 않으므로 `input` 값은 그대로다. 그 결과의 `core.uniqueViewers <= 0`으로 NO_DATA(422)를 판단하고(별도 `countCore` 쿼리를 없앤다), 같은 결과로 `input`을 만든다. AI 호출과 잠금 대기는 그 트랜잭션 밖이다(`InsightService`는 트랜잭션이 없다). **중복 접수(진행 중 작업 재사용)에서도 이 계산은 한다.** 중복 확인이 계산 뒤라서이고, 받아들이기로 했다.
3. **`input.range`는 대시보드와 같은 기간이다** = 응답 `range`(운영 기간과 겹치는 기간). 최상위 `from`·`to`와 중복 방지 키는 지금처럼 정규화한 요청 기간 그대로다(요청 기간 `2026-10-01 ~ 2026-11-08`이면 최상위는 그대로, `input.range`는 진열일 `2026-10-26 ~ 2026-11-08`).

### 1. 위치와 구성
| 클래스 | 역할 |
|---|---|
| `insight/dto/AiInsightInput` | AI 입력 모양(`range`, `collectionBasis`, `smallSampleRule`, `smallSample`, `metrics`, `smallSampleGroups`, `keyTargetGroups`, `keyTargetGap`(2026-11-09 ROC-212, 후보가 2개 미만이면 키 없음), `judgements`) |
| `insight/service/AiInsightInputMapper` | 대시보드 응답 → `AiInsightInput`. SQL 없음, 값을 새로 계산하지 않음 |
| `insight/service/InsightMetricNames` | 지표 이름·앞말 상수와 이름 만들기. 이름이 코드 여러 곳에 흩어지지 않게 한 곳에 둔다 |
| `insight/service/InsightService` | 계산 한 번(`ProductMetricsService`) → NO_DATA 판단 → `input` 생성 → 중복 확인 → AI 접수. `ProductMetricsQuery` 직접 사용은 없앴다 |

### 2. 요청 본문
`{ productId, from, to, unit: "week", input }`. `productId`·`from`·`to`·`unit`은 그대로다. `input`에는 기업 ID·소비자 ID·상품명·기업이 쓴 문장·`previous`·`trend[].days`를 넣지 않는다(AIR-010, ai#67 3절). 본문 크기는 2주 기간·고객군 17칸 장면에서 약 5.7KB(지표 81개)다.

### 3. 이름·값 규칙(ai#67 4·5절 그대로)
- **이름 = `{앞말} {지표}`**. 앞말: 없음(상품 전체), `{칸 시작일} 주`(추이 칸), `연령대 {g}`, `성별 {g}`, `연령대·성별 {g}`(가운데 점 U+00B7). 단위는 이름 끝 `(%)`·`(원)`·`(배)`. 가격 이름은 `100{amountUnit}당`이다.
- **지표 범위**: `조회 수`·`가상 구매 수`는 상품 전체·추이 칸만, `고유 조회자 수`·`고유 가상 구매자 수`·`가상 구매 전환율(%)`은 상품 전체·추이 칸·연령대·성별·연령대×성별, 95% 구간 하한·상한은 상품 전체·추이 칸·연령대·성별(교차 칸 없음), 노출 2개·가격 5개는 상품 전체만이다.
- **순서**: 상품 전체 → 추이 칸(날짜 순) → 연령대 → 성별 → 연령대×성별(`LinkedHashMap`, 같은 입력은 같은 순서).
- **비율은 대시보드 값 × 100이고 다시 반올림하지 않는다**(`0.153` → `15.3`). `diffRate`도 × 100(음수·100 초과 가능). 개수·금액은 정수. 자리만 옮기는 `BigDecimal.movePointRight`를 써서 소수 자릿수가 음수가 되지 않으므로 JSON에 지수 표기(`1.5E+1`)가 나가지 않는다(실제 AI 요청 본문으로 테스트).
- **값이 없는 지표는 `null`도 `0`도 아니라 키를 넣지 않는다**: 조회자 0명인 추이 칸·고객군의 전환율과 구간, 노출이 없을 때(`impression` null) 노출 2개, `pricePosition` null일 때 가격 5개, 카테고리 비교 2개(`categoryBaseline`이 `null`이거나 기존 평균·`ratio`가 없을 때. 2026-11-04 ROC-199부터 있으면 넣는다, 아래). 조회자·구매자·조회 수·구매 수 0은 그대로 넣는다.
- **추이 칸의 `고유 가상 구매자 수`는 ai#67 이름 그대로 `trend[].uniqueBuyers`다.** 핵심 지표의 고유 구매자와 뜻이 다르다(전환한 조회자, 칸마다 따로 세서 더해도 `core`와 같지 않다). 이름은 명세를 따랐고 뜻의 차이는 확인 필요에 남긴다.
- **`smallSampleGroups`**: `smallSample`이 `true`인 고객군 칸의 이름에 앞말을 붙인다(조회자 0명 칸·교차 칸 포함, 연령대 → 성별 → 교차 순서). 추이 칸의 소표본은 넣지 않는다(명세는 `segments`만).
- **`keyTargetGroups`**: `proposed.keyTargetGroups`(앞말 없음)에 그 이름이 속한 축의 앞말을 붙인다. 축은 `segments` 세 목록에서 이름이 같은 칸을 찾아 정한다(`30대`·`여`·`30대·여`는 겹치지 않는다). **어느 한 목록에서도 찾지 못하거나 둘 이상에서 찾으면 짐작하지 않고 `IllegalStateException`으로 멈춘다**(500, 응답에 내부 값 없음). 서버 계산과 변환이 어긋난 버그이므로 숨기지 않는다.
- **카테고리 비교 지표 2개(2026-11-04 ROC-199)**: `같은 카테고리 기존 상품 평균 가상 구매 전환율(%)` = `categoryBaseline.conversionRate` × 100(다시 반올림 없음), `기존 상품 대비 상대 반응(배)` = `categoryBaseline.ratio` 그대로(소수 둘째 자리 HALF_UP이라 ai 값 규칙을 만족, × 100 하지 않음). 값이 없으면 그 키를 뺀다. 테스트 상품 평균은 ai 명세에 없어 넣지 않는다. 상세는 [`2026-11-04-dashboard-category-baseline.md`](2026-11-04-dashboard-category-baseline.md).
- **고객군 비교값(2026-11-09 ROC-212, 공통 ADR-058 제안, [`2026-11-09-key-target-comparison.md`](2026-11-09-key-target-comparison.md))**: `{앞말} 전체 대비 배수(배)`(앞말 `연령대`·`성별`·`연령대·성별`, `proposed.segmentRatios[].ratio` 그대로, × 100 하지 않음, 그 칸의 전환율·구간 바로 뒤, 값이 없으면 키 생략), `핵심 타깃 1·2위 전환율 차이(%p)`(`proposed.keyTargetGap.diff` × 100, 마지막 고객군 지표 뒤), 최상위 `input.keyTargetGap { code }`(`close`·`distinct`). 후보가 2개 미만이면 차이 지표와 `keyTargetGap`은 둘 다 키를 넣지 않는다. `keyTargetGroups`는 대시보드의 전환율 순서를 그대로 따른다(다시 정렬하지 않는다). 이름은 `InsightMetricNames`에 있다. ai 명세 4절·3절 반영은 ai 쪽 확인 필요(위 ADR).
- **`judgements`**: `proposed.judgements`를 바꾸지 않고 그대로 넣는다(`{ key, label, judgement: { code, tone, label }, basis }`).
- **`smallSampleRule`**: `"고유 조회자 {설정값}명 미만"`(설정 `rocket.dashboard.small-sample-viewers`, 기본 30). `smallSample`은 `core.smallSample`이다.
- **`input.range.unitLabel`** 은 `"주"`다. 주 단위가 아닌 대시보드 응답으로는 변환하지 않는다(`IllegalStateException`).

### 4. 대시보드와 같은 값이라는 확인
API 테스트(`InsightInputApiTests`)가 같은 상품·기간의 `GET .../metrics?unit=week` 응답에서 이름 규칙대로 기대 지표를 펼쳐 AI 요청 본문의 `input.metrics`와 키 집합·값을 모두 비교하고(숫자 비교는 `compareTo`, `15`와 `15.0`은 같은 값), `judgements`·`keyTargetGroups`·`smallSampleGroups`·`range`·`collectionBasis`를 대조한다. 본문에 소비자 ID·기업 ID·상품명·기업 입력 문장이 없는지, 권한 확인에 실패한 요청과 NO_DATA는 AI를 부르지 않는지, 접수 한 번에 `countCore`가 한 번인지, 지표 계산은 트랜잭션 안·AI 호출은 트랜잭션 밖인지, 중복 접수가 같은 `jobId`를 주고 AI 접수를 한 번만 부르는지도 본다(중복 접수의 계산 횟수는 고정하지 않는다).

## 고려한 대안
- **AI가 backend AI 전용 API를 부름(pull, AI 서버 API 명세서 §8 `get_aggregated_metrics`)**: AI → backend 인증·내부 경로·AI 서버의 backend 주소 설정이 새로 필요하고, 접수 시점과 조회 시점의 값이 달라질 수 있어 ai#67이 택하지 않았다.
- **NO_DATA용 쿼리(`countCore`)와 `input`용 계산을 따로 부름**: 같은 접수가 같은 시점의 값을 두 번 읽어 값이 어긋날 수 있고, 지표 쿼리가 두 번 돈다. 계산 한 번으로 둘 다 쓰기로 했다.
- **중복 확인을 계산 앞으로 옮겨 중복 접수는 계산하지 않음**: 계산을 아끼지만 확인 순서(NO_DATA → 중복 → AI)와 키별 잠금 구조를 바꿔야 한다. 사용자 결정 2에서 계산을 허용했다. 지표 쿼리는 대시보드 3초 안에 끝나는 가벼운 쿼리라 받아들였다(재검토 필요하면 확인 필요 참고).
- **계산 결과를 `InsightService`가 트랜잭션 안에서 받아 AI까지 호출**: DB 연결을 AI 호출 동안 잡으므로 택하지 않았다. 지표 서비스가 자기 트랜잭션으로 끝나고 돌아온 뒤에 잠금·AI 호출을 한다.
- **`input.range`를 요청 기간으로**: 운영 기간 밖 날짜가 리포트의 기간으로 보인다. 대시보드와 같은 기간이어야 리포트와 대시보드가 같은 값을 보여 대시보드 `range`를 쓴다.
- **값이 없는 지표를 `null`·`0`으로 넣음**: `0`은 "전환율 0%"로 읽혀 사실과 달라지고, `null`은 AI 수치 검사가 숫자가 아닌 값으로 거절한다(ai#67 5절). 키를 뺀다.

## 영향
- 바뀌는 것: `insight` 패키지에 `AiInsightInput`·`AiInsightInputMapper`·`InsightMetricNames` 추가, `InsightService` 생성자가 `ProductMetricsService`·`AiInsightInputMapper`를 받음(`ProductMetricsQuery` 제거), AI 요청 본문에 `input` 추가. NO_DATA 판단이 `countCore` 직접 호출에서 대시보드 계산 결과(`core.uniqueViewers`)로 바뀌었다(결과는 같다: 운영 기간과 겹치는 부분의 고유 조회자 0명). 다만 NO_DATA로 끝나는 요청도 이제 지표 서비스를 거치므로, 운영 기간과 겹치지 않아 지표 SQL을 건너뛰던 경우에도 상품 재조회·카테고리 조회·가격 통계 계산은 한다(422 결과는 같다).
- 접수 응답·확인 순서·중복 규칙·키별 잠금·400 `INVALID_INPUT` → 500 변환은 그대로다(ROC-186 테스트 모두 통과, 본문 모양을 확인하던 한 테스트만 `input` 키를 더해 고쳤다).
- 접수 요청 한 번에 지표 SQL이 대시보드 조회와 같은 수만큼 돈다(`unit=week`이면 최대 5개: core, 추이, 고객군, 수집 점검, 가격 통계 계산. 주 칸 추이 SQL은 `unit=day`일 때만 한 번 더 돈다). 인사이트는 기업이 가끔 누르는 요청이라 부담이 작지만, 중복 접수도 계산하므로 연타하면 그만큼 돈다.
- 수정해야 할 문서: 공통 ADR-030(입력 경로·필드 이름·0명 고객군 표기를 닫는 초안은 ai 쪽 ROC-94가 만든다), AI 서버 API 명세서 §6·§8(pull·`get_aggregated_metrics` → push·`input`), 백엔드 API 명세서 §11(AI 본문). 이 저장소의 `2026-10-29-confluence-spec-gaps.md`·README에 반영했다.
- 후속: ai ROC-94(11/6, `InsightRequest.input` 수용), ~~ROC-161(카테고리 비교 지표 2개와 `category` 판정 카드를 같은 방식으로 더함)~~(2026-11-04 ROC-199에서 지표 2개를 더했고 판정 카드 `category`·`price`는 `proposed.judgements`에 들어 있어 그대로 들어간다), 가격 평가(FR-039)가 정해지면 `가격 평가 응답 수`·`가격 평가 '비싸다' 비율(%)` 추가, 이름을 바꾸거나 지표를 더하면 ai에 알림.

## 확인 필요
- **공통 ADR-030이 아직 "제안"이다.** 입력 경로(push)·필드 이름·서비스 간 인증·0명 고객군 표기가 ai#67로 닫혔지만 Confluence 공통 ADR은 반영 전이다.
- **AI 서버 API 명세서 §6·§8과 백엔드 API 명세서 §11이 아직 pull(`get_aggregated_metrics`)로 적혀 있다.** push·`input`으로 고쳐야 한다(ROC-94 문서 작업).
- **ai가 `input`을 받는 11/6 전까지**: ai develop은 `input`을 무시한다. 그때까지 AI가 쓰는 입력은 ai 쪽 기존 방식이라 리포트 값이 대시보드와 다를 수 있다.
- **리포트 머리의 기간·고유 조회자를 작업 결과에 담을지(ai#67 10절, ADR-040 3-3)**: 담는다면 AI가 `input.range`·`고유 조회자 수`를 그대로 돌려준다. 정해지지 않았다.
- **가격 평가(FR-039 '비싸다' 비율)**: ADR-029 미정이라 지표에 넣지 않았다.
- ~~**카테고리 비교(`categoryBaseline`, `category` 판정 카드)**: ROC-161 뒤에 `proposed`에 생기면 지표 2개와 판정 카드를 같은 규칙으로 더한다.~~ 2026-11-04 ROC-199에서 더했다.
- **추이 칸 `고유 가상 구매자 수`의 뜻 차이**: 이름은 ai#67 그대로지만 값은 "전환한 조회자"(칸마다 따로 셈)라 핵심 지표의 고유 가상 구매자 수와 뜻이 다르다. AI가 두 값을 같은 뜻으로 해석해 리포트에 쓸 위험이 있어 이름을 구분할지(ai·팀 확인) 정해야 한다.
- **요청 본문 크기**: 2주 장면에서 약 5.7KB다. 칸 수가 많은 긴 기간(운영 기간이 길고 추이 칸이 늘 때)에서 AI 서버의 본문 상한이 문제가 되지 않는지 확인하지 않았다(AI 서버 설정 확인 필요).
- **중복 접수에서도 계산을 한다**: 허용했지만 같은 기업이 같은 기간을 연타하면 AI는 한 번만 부르는데 DB 계산은 그만큼 돈다. 부담이 보이면 중복 확인을 계산 앞으로 옮기는 구조 변경을 검토한다(NO_DATA·중복 확인 순서와 잠금 범위를 함께 정해야 한다).
