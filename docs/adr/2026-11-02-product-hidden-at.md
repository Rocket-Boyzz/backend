# 상품 내린 시각 product."hiddenAt": 기록 방식·기존 데이터 채우기·지표 운영 기간 끝

- 상태: 확정
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-178(ROC-131·ROC-134 후속), 지표 정의 ROC-157 3.1·3.2절(ai PR #57 리뷰에서 backend가 받기로 함), Confluence 데이터 스키마 product · 요구사항정의서 FR-048, `2026-11-02-product-hide.md`, `2026-11-02-dashboard-core-metrics.md`, `2026-10-29-confluence-spec-gaps.md`

## 배경
지표 정의 3.1절은 운영 기간을 "시작: `product.listedAt`의 Asia/Seoul 날짜, 끝: 진열 중이면 오늘, 기업이 상품을 내렸으면(`status = hidden`) 내린 날"로 정하고, backend에 `product."hiddenAt"`(timestamptz, NULL 허용)을 요청했다. 내릴 때 채우고, 다시 진열하면 NULL로 되돌리며, 끝 날짜는 `hiddenAt`의 Asia/Seoul 날짜다.
ROC-131(상품 내리기)은 컬럼을 만들지 않고 `status`·`updatedAt`만 바꿨고, ROC-134(상품 지표)는 컬럼이 없어 내린 상품도 끝을 오늘로 뒀다(두 ADR의 "확인 필요"). 그래서 내린 상품의 지표 기간(`range.to`)이 오늘까지 늘어나고, 추이(ROC-135)의 날짜 축이 내린 뒤에도 길어진다.

## 결정

### 스키마 (V6 `V6__product_hidden_at.sql`)
- `product."hiddenAt" timestamptz` NULL 허용. 진열 중이면 NULL, 내린 상품이면 내린 시각.
- CHECK `"product_hiddenAt_check"`: `(status = 'hidden') = ("hiddenAt" is not null)`. 내린 상품은 반드시 내린 시각이 있고, 진열 중 상품은 없다. 다시 진열하는 경로가 생기면 `hiddenAt`을 NULL로 되돌려야 이 제약을 통과한다(지표 정의 3.1절과 같음).
- 이미 내린 상품은 `"hiddenAt" = "updatedAt"`으로 채운다. 진열된 상품의 내용은 수정하지 않고(BR-018, ADR-006), `updatedAt`을 바꾸는 코드는 내리기(`Product.hide`)뿐이라 내린 상품의 `updatedAt`이 내린 시각이다.
- 맨 앞에 `set local lock_timeout = '5s'`(V5와 같음). 컬럼 추가·채우기·제약 추가 동안 product가 잠기므로, 잠금을 오래 기다리면 마이그레이션을 실패시키고 다시 기동해 재시도한다.
- 번호: `git fetch` 뒤 origin/develop과 모든 원격 브랜치(열린 PR #89 `feat/ROC-135`, #90 `test/ROC-68-dashboard-rules` 포함)와 로컬 `feat/ROC-137`에 V6 이상이 없음을 확인하고 V6을 썼다.

### 내리기 `PATCH /company/products/{productId}` (ROC-131)
- `Product.hide(now)`가 `status = hidden`, `updatedAt`, `hiddenAt`을 같은 시각(DB `clock_timestamp()`)으로 바꾼다.
- 이미 내린 상품은 아무것도 바꾸지 않는다(멱등). `hiddenAt`은 처음 내린 시각 그대로다.
- 응답 필드는 바꾸지 않았다(`hiddenAt`을 응답에 넣지 않음).

### 상품 지표 `GET /company/products/{productId}/metrics` (ROC-134)
- 운영 기간 끝 = `hiddenAt`이 있으면 그 시각의 Asia/Seoul 날짜, 없으면 오늘(KST). 예: `2026-11-04T14:59:59Z`에 내리면 끝은 11-04, `15:00:00Z`면 11-05.
- 내렸는데 `hiddenAt`이 NULL인 행은 CHECK로 생기지 않지만, 생기면 끝을 오늘로 본다(ROC-134 동작). 상태를 따로 보지 않고 `hiddenAt` 값만 본다.
- 내린 날은 오늘을 넘지 않는다: 끝 = `min(kstDate(hiddenAt), kstDate(now))`. 내린 시각은 DB 시계(`clock_timestamp()`), 오늘은 앱 시계라 DB 시계가 앞서면 자정 근처에 내린 날이 앱의 오늘보다 하루 뒤일 수 있다.
- 끝이 시계 차이로 진열일보다 앞서면 진열일 하루로 본다(기존 규칙을 내린 날에도 적용).
- 나머지 기간 규칙은 `2026-11-02-dashboard-core-metrics.md` 그대로다.
  - 요청 기간은 운영 기간과 겹치는 부분만 계산하고 `range`에 그 기간을 돌려준다. 내린 날 뒤를 포함해 요청하면 내린 날까지로 잘린다.
  - 내린 날 뒤의 날짜만 요청하면(둘 다 보냄) 200 데이터 없음 모양(`core` 0, `conversionRate` null, `range`는 요청 기간)이다(3.2절).
  - 생략한 `to`는 운영 기간 끝(내린 날)으로 채운다. 그래서 내린 날 뒤의 `from`만 보내면 진열 중 상품에서 오늘 뒤의 `from`만 보낸 것과 같이 400 `INVALID_RANGE`다. 오류 메시지의 "종료일(오늘)"을 "종료일(오늘, 내린 상품은 내린 날)"로 고쳤다.
- 응답 필드는 더하지 않았다. 진행 중인 ROC-135(#89)·ROC-137과 겹치지 않도록 `ProductMetricsService`는 운영 기간을 만드는 한 줄과 오류 메시지만 바꿨고, 계산은 `KstDateRange.operatingPeriod(listedAt, hiddenAt, now)`에 두었다.

## 고려한 대안
- CHECK 없이 컬럼만 추가: 배포 순서에 덜 민감하지만, 내렸는데 시각이 없거나 진열 중인데 시각이 있는 행을 막지 못한다. 완료 기준("내린 상품에 내린 시각이 기록된다")과 3.1절의 "다시 진열하면 NULL"을 DB가 지키게 하려고 넣었다.
- 한쪽 방향만 CHECK(`status = 'hidden' or "hiddenAt" is null`): 옛 인스턴스의 내리기가 실패하지 않지만, 그 상품은 `hiddenAt`이 영영 비어 끝이 오늘로 남는다. 배포 때 옛 인스턴스를 멈추는 것으로 충분해 양방향으로 했다.
- 기존 hidden 행을 `listedAt`이나 마이그레이션 시각으로 채움: `listedAt`은 운영 기간을 하루로 줄이고, 마이그레이션 시각은 끝을 늦춘다. 내리기만 바꾸는 `updatedAt`이 실제 내린 시각에 가장 가깝다.
- 지표 서비스에서 `status`를 보고 끝을 정함: CHECK가 있어 `hiddenAt`만 봐도 같고, 서비스 변경을 한 줄로 줄일 수 있다.
- 내린 상품은 생략한 `to`를 오늘로 채움(내린 날 뒤의 `from`만 보내면 데이터 없음): "생략한 쪽은 운영 기간으로 채운다"는 ROC-134 규칙과 달라져 진열 중 상품과 같은 규칙(400)으로 뒀다.
- 내리기 응답에 `hiddenAt` 추가: 명세 §7 응답에 없는 필드라 이번에는 넣지 않았다.

## 영향
- 바뀌는 것: V6 마이그레이션, `Product`(`hiddenAt` 필드·`hide`), `KstDateRange.operatingPeriod`, `ProductMetricsService`(운영 기간 한 줄·`INVALID_RANGE` 메시지), 테스트(`ProductHiddenAtMigrationTests`, `SchemaMigrationTests` 컬럼 131개, `CompanyProductHideApiTests`, `ProductMetricsApiTests`, `KstDateRangeTests`, 상품을 직접 hidden으로 바꾸던 테스트 준비 코드가 `hiddenAt`도 채움), README, `docs/db-schema.html`.
- **배포 주의**: V6 적용 뒤 `hiddenAt`을 모르는 옛 인스턴스가 상품을 내리면 `hiddenAt`이 비어 CHECK 위반(500)으로 실패한다. 옛 인스턴스를 멈춘 뒤 새 인스턴스를 띄운다(롤링 배포로 두 버전이 함께 돌지 않게 한다).
- 운영자가 SQL로 기존 상품을 내릴 때도 `"hiddenAt"`을 함께 채워야 한다.
- frontend: 응답 모양은 같다. 내린 상품의 `range.to`가 오늘이 아니라 내린 날이 된다.
- 수정해야 할 문서: Confluence 데이터 스키마 product(컬럼·CHECK 추가, `2026-10-29-confluence-spec-gaps.md`에 추가), 백엔드 API 명세서 §10의 운영 기간 끝.
- 추이(ROC-135, #89 병합됨)도 같은 `KstDateRange`를 써서 내린 날의 칸에서 끝난다. 일 단위 마지막 칸은 내린 날, 주 단위 마지막 칸은 내린 날이 속한 주이고 `days`는 그 주에서 내린 날까지다(`ProductTrendApiTests`). `2026-11-02-dashboard-trend.md`의 확인 필요 항목을 고치고 상태를 일부 대체됨으로 바꿨다.
- 후속 작업: #90의 TC-DASH-007 "2026-11-05에 내렸다" 예는 연결 코드에서 `MetricsTestData.hide(product, hiddenAt)`을 쓰면 된다.

## 확인 필요
- 다시 진열(hidden → listed) 경로는 여전히 없다. 만들게 되면 `hiddenAt`을 NULL로 되돌리고, 운영 기간을 "마지막 진열 구간"으로 볼지 "처음 진열 ~ 끝"으로 볼지 지표 정의에서 정해야 한다.
- 배포 방식(옛 인스턴스 정지 후 기동)이 infra 배포 절차와 맞는지 infra 담당 확인이 필요하다.
- V6 전에 운영자가 SQL로 내린 기존 상품이 있으면 `updatedAt`이 내린 시각이 아닐 수 있다. 지표 API는 기업 소유 테스트 상품만 다루므로 지표에는 영향이 없다.
