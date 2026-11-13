# 상품·기간별 핵심 지표: GET /company/products/{productId}/metrics의 범위·산식·기간·오류

- 상태: 확정(일부 대체됨 → [2026-11-02-product-hidden-at.md](2026-11-02-product-hidden-at.md): 내린 상품의 운영 기간 끝은 `hiddenAt`의 KST 날짜 · [`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md): 칸마다 `smallSample` 추가 · [`2026-11-03-dashboard-judgements.md`](2026-11-03-dashboard-judgements.md): `impression`을 `proposed.impression`의 고유 노출자에 씀, core SQL이 `impression`도 읽음)
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-134(에픽 ROC-9), 후속 ROC-135~138, 지표 정의 ROC-157(ai PR #57 초안), Confluence 백엔드 API 명세서 §10 · 요구사항정의서 FR-032~034·FR-048·BR-007·BR-008·NFR-010 · 공통 ADR-010·016, `2026-11-02-product-hide.md`, `2026-10-29-role-access-rules.md`, TC-DASH-003~006

## 배경
ROC-134는 "상품과 기간별 조회·구매 행동 수와 참여자 수를 집계하고 고유 사용자 기준 전환율을 계산한다"이다. 완료 기준은 같은 예제 데이터에서 행동 수·사용자 수·전환율이 기준 산식과 일치하는 것이다.
API 명세서 §10은 응답 모양(`range`·`collection`·`core`·`conversionRate`·`trend`·`segments`, `basis` 예 "로그인한 소비자의 상세 조회·가상 구매"), 오류 400 `INVALID_RANGE`("기간이 잘못됨")·403 `FORBIDDEN_COMPANY`("다른 기업의 상품", AC-10), 빈 상태 규칙("수집된 이벤트가 없으면 core가 모두 0")을 정했다. 없는 상품(404 없음), 확인 순서, 조회자 0명일 때 `conversionRate` 값, `from`·`to`의 기본값·필수 여부(§14 미정), 양 끝 포함 규칙, 운영 기간 밖 요청, 반올림, `unit` 오류는 정하지 않았다.
산식·기간·반올림은 지표 정의 문서(ROC-157)가 정하는데, 아직 ai PR #57 초안이고 병합 전이다. 대시보드·AI가 같은 숫자를 쓰도록 이 초안을 기준으로 삼았다.

## 결정

### 범위
- 이번(ROC-134)에는 최소 API까지만 만든다. 응답은 `productId`, `range{from, to, unit, timezone}`, `collection{listedAt, basis}`, `core{views, purchases, uniqueViewers, uniqueBuyers}`, `conversionRate`.
- 만들지 않은 것: 추이 `trend`(ROC-135), 고객군 `segments`(ROC-136), 소표본 `smallSample`(ROC-137 → [`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md)), 비교·AI 입력 형식(ROC-138). 각 작업이 필드를 더하기 쉽게 집계 SQL(`dashboard/persistence/ProductMetricsQuery`)·서비스(`ProductMetricsService`)·응답(`ProductMetricsResponse`의 중첩 record)을 나눴다.
- 장바구니 지표는 응답에 넣지 않는다(BR-008).

### 산식 (ROC-157 초안 1·2절)
- 원천은 `behaviorEvent`뿐이다. `core`·`trend`·`segments`는 `product_view`·`virtual_purchase`만 세고 `cart_add`는 쓰지 않는다. `impression`은 서버 판정 `proposed.impression`에만 쓴다: 고유 노출자(`uniqueImpressed`)와 노출·조회가 모두 있는 소비자(`impressedViewers`, 노출 대비 조회율의 분자)(ROC-138, [`2026-11-03-dashboard-judgements.md`](2026-11-03-dashboard-judgements.md)).
- `views` = 기간 안 `product_view` 행 수. `purchases` = `virtual_purchase` 행 수(주문 항목 수, `quantity` 합이 아님).
- `uniqueViewers`·`uniqueBuyers` = 각각 서로 다른 `consumerId` 수. `consumer` 표와 조인하지 않아 탈퇴 소비자의 이벤트도 센다.
- 집계는 SQL 한 번이다. 안쪽에서 `consumerId`별로 묶어 종류별 행 수를 세고(`product_view`·`virtual_purchase`·`impression` 세 종류), 바깥에서 그 합(조회·구매 행 수)과 소비자 수를 센다(ROC-138에서 노출 집계를 더하며 바꿈, 값은 이전과 같다). 조건은 상품 같음·이벤트 종류 세 개·`occurredAt` 범위로 V1 인덱스 `("productId","eventType","occurredAt")`를 탄다(`ProductMetricsQueryTests`가 계획에서 확인).

### 전환율 (초안 2.2·6절)
- `conversionRate` = `uniqueBuyers ÷ uniqueViewers`, 0~1 비율. 나눈 원래 값을 소수 셋째 자리에서 `BigDecimal` `RoundingMode.HALF_UP`으로 **한 번만** 반올림한다(예: 2/3 → 0.667, 1/6 → 0.167, 1/16 → 0.063).
- 끝의 0은 지워 내보낸다(0.150 → `0.15`, 1.000 → `1`, 0 → `0`). 초안 7절 응답 예와 같은 모양이다. 10.000처럼 지우면 지수 표기가 되는 값은 정수로 둔다(`10`).
- `uniqueViewers`가 0이면 `null`이다. 0으로 채우지 않는다. 키는 항상 있다(`"conversionRate": null`).

### 기간 (초안 3.1~3.3절)
- `from`·`to`는 `YYYY-MM-DD`이고 Asia/Seoul 날짜로 양 끝을 포함한다. 날짜 D = `occurredAt`이 D 00:00 KST 이상 D+1 00:00 KST 미만(예: `2026-11-01T14:59:59Z`는 11-01, `15:00:00Z`는 11-02).
- 운영 기간 = `product.listedAt`의 KST 날짜 ~ 오늘(KST). 날짜 단위라 진열일의 진열 시각 전 이벤트도 진열일에 든다. ~~내린 상품도 끝은 오늘이다(`hiddenAt` 컬럼 없음, 만들지 않았다).~~ ROC-178에서 바뀜: 내린 상품의 끝은 `hiddenAt`의 KST 날짜(오늘을 넘지 않음, [`2026-11-02-product-hidden-at.md`](2026-11-02-product-hidden-at.md)). 서버 시계가 늦어 오늘이 진열일보다 앞서면 진열일 하루로 본다.
- 생략한 쪽은 운영 기간으로 채운다: `from` 없으면 진열일, `to` 없으면 오늘. 둘 다 없으면 운영 기간 전체.
- 채운 뒤 `from > to`면 400 `INVALID_RANGE`다. 둘 다 보낸 경우뿐 아니라 한쪽만 보내 뒤집힌 경우(오늘 뒤의 `from`만, 진열일 앞의 `to`만)도 같다.
- 요청 기간은 운영 기간과 겹치는 부분만 계산하고, `range`에 그 기간을 돌려준다(예: 운영 10-26~11-08, 요청 10-20~11-15 → 10-26~11-08).
- 겹치는 날이 없으면 200 데이터 없음 모양(`core` 모두 0, `conversionRate` `null`)이고, 계산한 기간이 없으므로 `range`는 요청 기간(생략한 쪽은 채운 값) 그대로다.
- "오늘"은 애플리케이션 시계 빈(`common/config/ClockConfig`, `Clock.systemUTC()`)으로 정한다. 테스트는 멈출 수 있는 시계(`support/MutableClock`)로 바꿔 실행한 날과 관계없이 같은 결과를 확인한다.

### 입력 형식
- `from`·`to`: 앞뒤 공백을 지운 뒤 정확히 ASCII 숫자 `YYYY-MM-DD`이고 실제 있는 날짜여야 한다. `2026-11-1`, `2026/11/01`, `2026-02-30`, `+2026-11-01`, 시각이 붙은 값, 전각 숫자는 400 `INVALID_RANGE`. 틀린 항목은 모두 `details.fields`(`[{field, reason}]`)에 담는다. 뒤집힌 기간은 보낸 쪽(둘 다면 `from`) 하나를 담는다.
- `unit`: 소문자 `day`·`week`만. 생략하면 `day`. `range.unit`에 돌려주기만 하고 `core`에는 영향이 없다(추이에서 쓴다). 그 밖의 값(`DAY`, `month` 등)은 400 `INVALID_INPUT`(`details.fields` unit).
- 빈 문자열은 보내지 않은 것과 같다(장보기 목록 API와 같은 규칙).
- 새 오류 코드 `INVALID_RANGE`(400) "조회 기간이 올바르지 않습니다. 날짜는 YYYY-MM-DD로, 시작일은 종료일보다 늦지 않게 입력해 주세요." 이름은 명세 그대로, 메시지는 명세에 없어 정했다.

### 권한과 확인 순서
1. 토큰 없음 401 `UNAUTHORIZED`, 소비자·운영자 403 `FORBIDDEN`(경로 규칙 `/company/**`, 바꾸지 않음)
2. 형식이 틀린 `productId`: 400 `INVALID_INPUT`(다른 API와 같음)
3. 없는 상품: 404 `PRODUCT_NOT_FOUND`(장보기 상세·상품 내리기와 같은 코드)
4. 다른 기업 상품, `companyId`가 NULL인 기존 상품: 403 `FORBIDDEN_COMPANY`(`Ownership.requireOwnedBy`). 응답에 그 상품의 지표·진열 정보를 싣지 않는다.
5. 날짜 형식·순서 400 `INVALID_RANGE` → `unit` 400 `INVALID_INPUT`
- 소유 확인이 입력 검증보다 먼저라, 남의 상품·없는 상품에는 쿼리 값과 관계없이 403·404다(상품 내리기와 같은 순서).
- 내린(hidden) 상품도 상태로 막지 않고 소유 확인만 한다. 이미 수집된 데이터는 계속 조회된다(FR-048, `2026-11-02-product-hide.md` 확인 필요 항목에 대한 답).

### `collection`
- `listedAt` = `product.listedAt`(처음 진열 시각, 반응 수집 시작). `basis` = "로그인한 소비자의 상세 조회·가상 구매"(명세 §10 응답 예 문구).

## 고려한 대안
- 반올림을 PostgreSQL `round(numeric, 3)`으로: 결과는 같지만 null·지수 표기 처리를 서비스에서 한 곳에 두려고 `BigDecimal`로 했다. 단위 테스트로 HALF_UP(1/16 → 0.063)을 확인한다.
- 소수 셋째 자리 고정(`0.150`): JSON 숫자로는 같지만 초안 응답 예(`0.15`)와 맞추려고 끝의 0을 지웠다.
- 조회자 0명이면 0: 초안 2.2절대로 `null`. 화면은 `-`로 보인다.
- 운영 기간과 겹치지 않으면 400: 초안 3.2절이 데이터 없음 모양으로 답한다고 정했다.
- 겹치지 않을 때 `range.from`·`to`를 `null`: 화면이 날짜를 그대로 쓰다 깨질 수 있어 요청 기간을 돌려줬다.
- 한쪽만 보내 뒤집힌 기간을 데이터 없음으로: `range`가 뒤집힌 채 나가거나 임의 날짜를 만들어야 해서, 둘 다 보낸 경우와 같은 400으로 했다.
- `unit` 오류도 `INVALID_RANGE`: `unit`은 기간이 아니라 표시 단위라 메시지("조회 기간이…")가 맞지 않아 공통 `INVALID_INPUT`으로 했다.
- 입력 검증을 소유 확인보다 먼저: 남의 상품에 틀린 기간을 보내면 400을 받고 고쳐 보내도 403이다. 상품 내리기·등록 건 API와 같이 404 → 403 → 400으로 맞췄다.
- "오늘"을 DB 시계(`now()`)로: 테스트에서 고정할 수 없어 애플리케이션 시계 빈으로 했다.
- 집계 결과를 미리 쌓는 표(일별 집계): 지금 데이터 규모에서는 인덱스 한 번 읽기로 충분하고, 스키마 변경 없이 시작한다. 3초를 넘기면 다시 본다.

## 영향
- 바뀌는 것: 새 `dashboard`(controller·dto·persistence·service), `common/config/ClockConfig`, `ErrorCode.INVALID_RANGE`, 테스트(`ProductMetricsApiTests`·`ProductMetricsQueryTests`·`ConversionRateTests`·`KstDateRangeTests`, TC-DASH-003~006 `@todo` 제거와 `bdd/DashboardSteps`, `support/MutableClock`·`TestClockConfiguration`, `TestcontainersConfiguration`이 시계 설정을 가져옴), README.
- 바꾸지 않은 것: 마이그레이션, 경로 규칙, 상품·이벤트·주문 코드.
- frontend: `conversionRate`가 `null`이면 `-`와 "조회자 없음", `core`가 모두 0이면 "아직 수집된 반응이 없습니다."와 `collection.listedAt`. 퍼센트는 `conversionRate × 100`을 소수 첫째 자리로(0.15 → 15.0%). `range`는 실제 계산한 기간이라 요청과 다를 수 있다.
- 수정해야 할 문서: 백엔드 API 명세서 §10(404, 확인 순서, null, 반올림, 기간 기본값·포함 규칙·겹침, `unit` 오류, `INVALID_RANGE` 메시지·details). `2026-10-29-confluence-spec-gaps.md`에 한 줄 추가했다.
- 후속 작업: ROC-135(`trend`, `unit` 사용, 초안 3.4절 전환 귀속), ROC-136(`segments`), ROC-137(`smallSample`, 30명 기준 설정 → [`2026-11-02-dashboard-small-sample.md`](2026-11-02-dashboard-small-sample.md)), ROC-138(비교·AI 입력). 모두 `ProductMetricsQuery`에 쿼리를 더하고 같은 기간 해석(`KstDateRange`)을 쓴다.

## 확인 필요
- ROC-157 초안(ai PR #57)이 병합 전에 바뀌면(산식·반올림·null·기간 규칙) 이 API와 테스트를 맞춘다.
- ~~`product."hiddenAt"`이 없다. 초안 3.1절은 내린 상품의 운영 기간 끝을 내린 날로 두자고 하지만, 컬럼이 생길 때까지 끝은 오늘이다. 내린 뒤에는 이벤트가 없어 `core`는 같고, 추이(ROC-135)의 날짜 축만 길어진다. 컬럼 추가(마이그레이션·내리기 API)는 담당 확인이 필요하다.~~ ROC-178에서 해결(V6 `hiddenAt`, [`2026-11-02-product-hidden-at.md`](2026-11-02-product-hidden-at.md)).
- 초안 8절: 운영 기간 중간부터 고른 기간에서는 기간 전에 조회하고 기간 안에 산 소비자 때문에 전환율이 1을 넘을 수 있다. 지금은 그대로 계산한다(값이 1을 넘어도 자르지 않음).
- `listedAt`은 스키마에서 NOT NULL이라 "진열된 적 없는 상품"은 `product` 행이 없다(승인 전 등록 건은 상품 ID가 없어 404). 따로 처리하지 않았다.
- 오류 코드 `INVALID_RANGE`의 메시지와 `unit` 오류 코드(`INVALID_INPUT`)는 제안이다. ROC-14에서 확정한다.
- 3초 응답(NFR-010)은 인덱스 사용만 테스트로 확인했고, 실제 규모의 부하 측정은 하지 않았다.
