# 카테고리 가격 참고 통계: 조회할 때 계산·결과가 바뀔 때만 저장, 100g(ml)당 중앙값·25~75% 분위수(V9 medianPrice), 표본 부족은 insufficient

- 상태: 확정
- 날짜: 2026-11-03
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-123(가격 통계 API)·ROC-124(표본 부족 처리)·ROC-159(산식, 댓글 2026-11-02)·ROC-180(전체 중량), 프론트 ROC-179, ai PR #60 `docs/data/category-price-stat.md`(1~4절이 산식 원본), Confluence 백엔드 API 명세서 §5 #10 · 공통 ADR-014(기준가가 없으면 가격을 만들지 않음) · ADR-029(가격 위치) · ADR-035[제안](중앙값·25~75%) · ADR-041(전체 중량, 9207810), `2026-11-03-product-total-amount.md`, `2026-10-29-role-access-rules.md`(#10), `2026-10-29-confluence-spec-gaps.md`

## 배경
ROC-123은 `GET /categories/{categoryId}/price-stats`로 세부 카테고리의 가격 중앙값·25% 값·75% 값·표본 수·기준 시점을 달라고 한다. 응답은 `{ categoryId, status: "ok"|"insufficient", sampleCount, medianPrice, p25Price, p75Price, methodVersion, computedAt }`이고 표본이 부족하면 가격 세 개가 null이다. 프론트 ROC-179가 이 이름을 이미 쓴다.
ROC-124는 통계를 낼 수 없을 때 임의 가격 대신 사유를 보이라고 하고, "표본 부족과 공급처 실패를 구분한다"고 한다.

산식은 ai `docs/data/category-price-stat.md`(PR #60)가 정했다.
- 100g(ml)당 가격 = `price * 100.0 / totalAmount`. 상품마다는 반올림하지 않는다.
- 표본: 같은 세부 카테고리, `productType = 'existing'`, `status = 'listed'`, `totalAmount IS NOT NULL`, `amountUnit = category.amountUnit`.
- `percentile_cont` 0.5·0.25·0.75(선형 보간)와 평균. 네 값만 `::numeric` 뒤 `round()`(0.5 올림).
- 표본 5개 미만이면 `insufficient`, 네 가격 NULL, `sampleCount`·`sampleProductIds`는 채운다. `methodVersion` = `v1-per100-median-iqr`.

V1의 `categoryPriceStat`에는 중앙값 칸이 없고, CHECK `(status = 'ok') = ("avgPrice" is not null)`과 "낱개 가격 기준" 설명이 있었다. V9 전에는 이 표에 쓰는 코드가 backend·ai·적재 스크립트 어디에도 없었다(2026-11-03 조직 코드 검색).
ai 문서 6절은 "적재 스크립트가 계산해 넣는다"를 제안했지만 누가 실행할지는 확인 필요로 남겼다(8절).

## 결정

### 계산 시점 (사용자 결정)과 저장 판정 (PR #114 리뷰 결정)
- 조회할 때 백엔드가 계산한다. AI 서버를 부르지 않는다.
- 요청을 받으면 **매번** 그 카테고리의 지금 표본으로 통계를 SQL로 계산하고(저장하지 않는 `select`), 현재 행(가장 최근 `computedAt`, 같으면 `id`가 큰 행)과 비교한다.
  - 아래 중 하나면 계산 결과를 새 행으로 INSERT하고 그 행을 돌려준다. 이전 행은 지우지 않는다.
    - 행이 없다.
    - `methodVersion`이 지금 산식(`v1-per100-median-iqr`)과 다르다.
    - 계산 결과가 다르다. 비교 대상은 `status`, `sampleCount`, 네 가격(`medianPrice`·`refLowPrice`·`refHighPrice`·`avgPrice`), `sampleProductIds`(id 순서로 정렬된 배열)다.
  - 모두 같으면 저장된 행(그 행의 `computedAt`)을 그대로 돌려준다.
- 그래서 `computedAt`은 "지금 결과를 처음 계산해 저장한 시각"이다. 응답할 때마다 지금 데이터로 결과가 같은지 확인했으므로, 응답 값은 항상 조회 시점의 표본과 맞다.
- 상품 시각(`createdAt`·`updatedAt`)은 보지 않는다. 상품 추가·수정·삭제, 다른 카테고리로 옮김, `category.amountUnit` 변경이 시각과 관계없이 모두 다음 조회에 반영된다. 계산은 그 문장이 보는 커밋된 데이터 기준이라, 계산 뒤에 커밋된 적재도 다음 조회에서 결과가 달라져 반영된다.
- 한 카테고리 계산은 표본 수십 개를 `("categoryId", status)` 인덱스로 읽는 집계 한 번이라 매번 해도 가볍다.
- 동시 요청이 둘 다 새 행을 넣으면 같은 내용의 행이 둘 생긴다. 허용한다(사용자 결정). 잠그지 않는다: 두 행은 내용이 같고 다음 조회는 고정된 순서로 하나를 고른다. 잠금(advisory lock 등)은 중복 행 하나를 막는 대신 조회를 기다리게 한다.
- 새 행의 `computedAt`은 넣는 순간의 DB 시계(`clock_timestamp()`)다. 트랜잭션 시작 시각(`now()`)이 아니라서 뒤에 넣은 행이 가장 최근 행이 된다.

### 산식 구현
- ai 문서 3절 계산 SQL을 그대로 쓰고, 표본 수 기준(insufficient이면 네 가격 NULL)을 더했다(`CategoryPriceStatQuery.compute`, 저장하지 않는 `select`). 비교·저장 여부는 서비스가 정한다. 표본 최소 수 5와 산식 버전은 `CategoryPriceStatService`의 상수다.
- ai 문서 4절 파이/케익 예시(표본 13개 → 중앙값 1,863 · 25% 1,370 · 75% 1,888 · 평균 1,700)를 테스트 데이터로 재현해 숫자를 확인했다(`CategoryPriceStatsApiTests`).

### V9 마이그레이션 (`V9__category_price_stat_median.sql`)
- `"medianPrice" integer`(NULL 허용)를 더한다.
- V1 CHECK `categoryPriceStat_check`(avgPrice만 봄)를 지우고 두 개를 건다.
  - `categoryPriceStat_prices_check`: ok면 `medianPrice`·`refLowPrice`·`refHighPrice`·`avgPrice`가 모두 NOT NULL, insufficient면 모두 NULL.
  - `categoryPriceStat_price_order_check`: `refLowPrice <= medianPrice <= refHighPrice`. 분위수는 비율이 커지면 줄지 않고 반올림도 순서를 뒤집지 않는다. 평균은 범위 밖일 수 있어(ai 문서 3절 스프) 넣지 않았다.
- `refLowPrice`·`refHighPrice` 이름은 그대로 두고 뜻만 "100g(ml)당 25%/75% 분위수"로 바꾼다. ai 문서 SQL이 이 이름을 쓴다. 응답 이름은 `p25Price`·`p75Price`다.
- 표·컬럼 comment의 "낱개 가격 기준 평균가·참고 범위"를 100g(ml)당 기준으로 고쳤다.
- `lock_timeout = '5s'`는 V6~V8과 같다.
- V9 전 행: 쓰는 코드가 없어 없다고 본다. 사람이 넣은 행이 있다면 가격 칸이 모두 NULL인 insufficient 행만 통과한다. ok 행(medianPrice 없음)이나 가격 칸이 하나라도 든 insufficient 행이 있으면 새 CHECK 때문에 V9가 실패하고 V8에 머문다(마이그레이션 테스트로 확인). 그때는 행을 지우지 말고 출처를 확인한다.
- 컬럼 136개 → 137개.

### 응답
- 200 `{ categoryId, status, sampleCount, medianPrice, p25Price, p75Price, methodVersion, computedAt, amountUnit }`.
  - `medianPrice`·`p25Price`·`p75Price`는 100g(ml)당 원 단위 정수다. `insufficient`면 키를 빼지 않고 `null`이다.
  - `sampleCount`는 0일 수 있다.
  - `computedAt`은 ISO 8601 UTC다.
- **`amountUnit`(`g`·`ml`)을 Jira 필드 뒤에 더했다.** 화면이 "100g당/100ml당"을 구분해야 하고, ROC-159 댓글이 응답에 단위를 넣자고 제안했다. 값은 그 카테고리의 지금 `category.amountUnit`이다(표본 조건도 같은 값을 쓴다).
- `avgPrice`·`sampleProductIds`는 저장만 하고 응답에 넣지 않는다(Jira: 기존 명세의 avgPrice·refLowPrice·refHighPrice는 쓰지 않음, ai 문서 3절: 평균은 화면·계산에 쓰지 않음).

### 표본 부족·사유 (ROC-124)
- 통계를 낼 수 없으면 임의 가격을 만들지 않고 `status: "insufficient"`와 `sampleCount`(0 포함)로 알린다(ADR-014). HTTP는 200이다(일부 항목이 없을 때 200 + `status`, 공통 규칙).
- 기존 상품이 0개인 카테고리(적재 전·적재 실패)도 insufficient(0)이다. 중량이 모두 NULL이거나 단위가 모두 달라 빠진 경우도 같다.
- 내린(hidden) 기존 상품, 기업 테스트 상품(upcoming)은 표본에서 빠진다.
- "공급처 실패"(기존 상품 적재·수집 실패)는 백엔드가 요청 시점에 알 수 없어 구분하지 않는다(아래 확인 필요).

### 오류
명세 #10 오류 표(`NOT_LEAF_CATEGORY` 400, `PRICE_STATS_NOT_FOUND` 404)에 있는 코드는 그대로 쓰고, 표에 없는 경우만 기존 공통 코드를 쓴다. 표에 없는 새 코드는 만들지 않는다.

| 경우 | 응답 | 근거 |
|---|---|---|
| `categoryId`가 int 범위의 ASCII 10진 정수가 아님(`abc`, `1.5`, `2147483648`, `0x10`, `+5`, 전각 `５`, 앞뒤 공백) | 400 `INVALID_INPUT`, `details.fields` `[{ field: "categoryId", reason: "카테고리 ID는 정수로 입력해 주세요." }]` | 명세 표에 형식 오류 코드가 없어 공통 코드. 수정본 저장·장보기 목록의 categoryId 형식 검사와 같은 코드·사유. 정규식 `-?[0-9]+`로 먼저 거른 뒤 `Integer.parseInt`한다(`parseInt`만 쓰면 `+5`·전각 숫자를 받고, Spring 숫자 변환은 `0x10`을 16진으로 읽는다). 앞의 `-`는 장보기 목록처럼 허용하고 없는 카테고리로 404다 |
| 없는 카테고리 | 404 `NOT_FOUND`(메시지 "카테고리를 찾을 수 없습니다.") | 명세 표의 404 `PRICE_STATS_NOT_FOUND`는 "아직 계산된 통계가 없음"이라 카테고리가 없는 경우와 뜻이 달라 공통 코드. 통계 행을 만들지 않는다 |
| 세부 카테고리(depth 3)가 아님 | 400 `NOT_LEAF_CATEGORY`(메시지 "세부 카테고리(depth 3)가 아닙니다. 가격 참고 정보는 세부 카테고리에서만 볼 수 있습니다.", `details` 없음) | 명세 #10 오류 표. `ErrorCode`에 새로 더했다. 통계 행을 만들지 않는다 |
| 비회원·잘못된 토큰 | 401 `UNAUTHORIZED` | 기존 경로 규칙 |
| 소비자·운영자 | 403 `FORBIDDEN` | 기존 경로 규칙 `RoleAccessRules.COMPANY_PATHS`의 `/categories/*/price-stats/**`(기업만). 역할 확인이 형식 검사보다 먼저다 |

- `PRICE_STATS_NOT_FOUND`는 생기지 않는다. 행이 없으면 그 자리에서 계산해 넣는다.
- PR #114 첫 구현은 세부 카테고리가 아닌 경우를 `INVALID_INPUT`으로 냈고 "새 코드를 만들지 않기로 했다(사용자 결정)"고 적었다. 사용자 결정이 아니었고 명세 표에 코드가 있어 리뷰에서 `NOT_LEAF_CATEGORY`로 바로잡았다.

## 한계
- 저장 행 수: 결과가 바뀔 때마다 행이 하나씩 늘어난다(같은 결과는 늘지 않음). 동시 요청이 겹치면 같은 내용의 행이 더 생길 수 있다.
- 사람이 정렬하지 않은 `sampleProductIds`로 넣은 행은 결과가 같아도 다르다고 보고 새 행을 넣는다(손해는 행 하나).
- `computedAt`은 "이 결과가 처음 나온 시각"이라, 결과가 오래 같으면 오래된 시각이 보인다. 화면 문구가 "갱신 시각"이면 뜻이 다를 수 있다(아래 확인 필요).

## 고려한 대안
- 적재 스크립트가 계산해 넣기(ai 문서 6절 제안): 적재 경로마다 계산을 챙겨야 하고, 적재 전·실패한 카테고리는 행이 없어 404(`PRICE_STATS_NOT_FOUND`)가 된다. 조회 때 계산하기로 했다(사용자 결정).
- 배치·기동 시점 계산: 적재와 시점이 어긋나 오래된 값을 줄 수 있다.
- 상품 시각으로 바뀜 판정(`greatest("createdAt", "updatedAt") > computedAt`, PR #114 첫 구현): 계산을 건너뛸 수 있지만, 적재 트랜잭션이 `now()`(트랜잭션 시작 시각)로 시각을 채운 뒤 이 API의 스냅숏보다 늦게 커밋하면 옛 통계가 계속 남는다. 행 삭제·카테고리 이동·`category.amountUnit` 변경과 `updatedAt`을 바꾸지 않는 수정도 놓친다. 계산이 가벼워 리뷰에서 매번 계산·비교로 바꿨다.
- 매번 계산하고 결과가 같아도 새 행 넣기: 행이 조회 수만큼 늘고, `computedAt`이 의미 없이 바뀐다.
- 잠금으로 중복 계산 막기: 위 "계산 시점" 참고.
- Java에서 분위수 계산: ai 문서의 SQL과 결과가 같은지 따로 맞춰야 해서 SQL을 그대로 썼다.
- 컬럼 이름을 `p25Price`·`p75Price`·`medianPricePer100`으로 바꾸기: ai 문서 SQL과 어긋나 이름은 두고 comment와 응답 이름만 정했다.
- `amountUnit`을 빼기: 화면이 카테고리 목록에서 단위를 다시 찾아야 해서 넣었다.

## 영향
- 바뀌는 것: `V9__category_price_stat_median.sql`(새 파일), `category/controller/CategoryController`(메서드 추가), `category/service/CategoryPriceStatService`·`category/persistence/CategoryPriceStatQuery`·`CategoryPriceStat`·`CategoryPriceStatValues`·`category/dto/CategoryPriceStatsResponse`(새 파일), `common/error/ErrorCode`(`NOT_LEAF_CATEGORY` 추가), 테스트 `CategoryPriceStatsApiTests`·`CategoryPriceStatMedianMigrationTests`(새 파일), README, `docs/db-schema.html`. 역할 규칙은 바꾸지 않았다.
- frontend(ROC-179, 강태훈): 필드 이름은 Jira 그대로이고 `amountUnit`이 더해졌다. `status === "insufficient"`면 가격 세 개가 `null`이고 `sampleCount`로 "같은 소분류 상품이 N개뿐"을 보인다(0 포함).
- 데이터(조승현): 통계는 백엔드가 조회 때 계산하므로 적재 스크립트가 `categoryPriceStat`에 넣을 필요가 없다. 기존 상품을 추가·수정·삭제하면 다음 조회에 그대로 반영된다. ai 문서 6절·8절의 "계산 시점"을 고쳐야 한다.
- 수정해야 할 문서: Confluence 백엔드 API 명세서 §5 #10(응답·오류), 데이터 스키마(categoryPriceStat), 공통 ADR-029(평균가 → 중앙값) — `2026-10-29-confluence-spec-gaps.md`.

## 확인 필요
- 공급처 실패 구분(ROC-124 "표본 부족과 공급처 실패를 구분한다"): 기존 상품 적재·수집이 실패해도 백엔드는 요청 시점에 그 사실을 알 수 없어 표본 부족(0개 포함)과 구분하지 않았다. 구분하려면 적재 결과(카테고리별 성공·실패와 시각)를 DB에 남기는 표나 칸이 필요하다(데이터 담당과 정함).
- 운영자 접근: 경로 규칙상 기업만 부른다. 운영자 상세(SCR-026)가 같은 기준값을 보여야 하면 운영자 허용을 따로 정한다.
- 명세 오류 코드 `PRICE_STATS_NOT_FOUND`는 조회 때 계산해 생기지 않는다. 공통 오류 코드 목록(ROC-14)에서 지울지.
- `computedAt`의 화면 문구: "이 결과가 처음 계산된 시각"이라 "갱신 시각"보다 "기준 시점"이 맞다(프론트 ROC-179).
- ADR-029 가격 위치 기준을 평균가에서 중앙값으로 바꾸는 공통 ADR 수정(ai 문서 8절).
- 표본 최소 수 5(ai 문서 8절, 시연 카테고리 중 insufficient인 곳 있음).
- 100g(ml)당 가격이 integer 범위를 넘는 상품(예: 전체 중량 0.01g에 큰 가격)은 계산이 500으로 실패한다. 적재 데이터에서 생기지 않는다고 보고 막지 않았다.
