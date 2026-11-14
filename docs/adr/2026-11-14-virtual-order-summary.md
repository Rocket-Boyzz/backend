# 본인 가상 주문 누적 합계("지킨 돈")는 GET /virtual-orders/summary가 집계 쿼리 한 번으로 { totalAmount, orderCount }를 준다

- 상태: 확정(근거 공통 ADR-077은 제안)
- 날짜: 2026-11-14
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-338, 공통 ADR-077(제안, 2026-11-14), FR-049 · NFR-006, [2026-11-02-virtual-order-lookup.md](2026-11-02-virtual-order-lookup.md) · [2026-10-29-virtual-order-api.md](2026-10-29-virtual-order-api.md) · [2026-10-30-virtual-order-limits.md](2026-10-30-virtual-order-limits.md) · [2026-10-29-role-access-rules.md](2026-10-29-role-access-rules.md)

## 배경
마이페이지의 "지킨 돈"은 소비자 본인 가상 주문 전체의 `totalAmount` 합이다(공통 ADR-077). 가상 주문에는 취소 개념이 없어 모든 주문을 넣고, 기간 구분 없이 전체를 누적한다. 합계는 서버가 계산하고 주문 수도 함께 준다. 지금 API는 주문 목록(커서 페이지)과 상세뿐이라 합계를 얻으려면 목록을 끝까지 받아 더해야 한다.

## 결정
- `GET /api/v1/virtual-orders/summary` → 200 `{ totalAmount, orderCount }`. 둘 다 JSON 정수이고 다른 객체로 감싸지 않는다. 기존 응답 필드는 바꾸지 않는다.
  - `totalAmount`: 본인 `virtualOrder.totalAmount`의 합(원, 0 이상). 합계 컬럼이 bigint라 `long`이다(int를 넘을 수 있다, 2026-10-30-virtual-order-limits).
  - `orderCount`: `virtualOrder` 행 수다. 품목(`virtualOrderItem`) 수가 아니다.
  - 주문이 없으면 `{ totalAmount: 0, orderCount: 0 }`이다.
- 쿼리는 집계 한 번이다: `select coalesce(sum("totalAmount"), 0), count(*) from "virtualOrder" where "consumerId" = :consumerId`(`VirtualOrderStore.summarize`). 품목을 읽지 않아 N+1이 없다. 스키마·마이그레이션은 바꾸지 않는다. `virtualOrder_consumerId_createdAt_idx`의 첫 컬럼으로 그 소비자의 행만 찾는다(합계 컬럼은 행에서 읽으므로 커버링 인덱스는 아니다. 아래 확인 필요).
- 확인 순서는 주문 조회와 같다(2026-11-02-virtual-order-lookup): 역할(경로 규칙 `/virtual-orders/**` 소비자 전용, 기업·운영자 403 `CONSUMER_ONLY`) → 토큰 없음 401 `UNAUTHORIZED` → 토큰의 소비자 행 없음 401 `UNAUTHORIZED` → 탈퇴 403 `ACCOUNT_WITHDRAWN`. 입력(경로·쿼리)이 없어 형식 검사 단계는 없다.
- 사용자 식별은 토큰의 소비자 ID로만 한다(`Ownership.requireConsumer`, 조회 조건으로 쓴다). 쿼리 파라미터에 `consumerId`를 보내도 무시한다. NFR-006을 지킨다.
- 경로: `/summary`는 더 구체적인 리터럴 매핑이라 `GET /virtual-orders/{virtualOrderId}`보다 우선한다(선언 순서와 무관). 주문 ID로 해석돼 400 `INVALID_INPUT`이 되지 않는다(테스트로 확인). 서비스는 읽기 전용 트랜잭션이다.
- 테스트: `VirtualOrderSummaryApiTests`(합계·주문 수, 0/0, 다른 소비자 제외, 권한·탈퇴, 경로 충돌, SQL 수 = 소비자 확인 1 + 집계 1이고 주문·품목 수와 무관).

## 고려한 대안
- `GET /virtual-orders` 목록 응답에 합계 필드를 넣기: 목록은 커서 페이지라 합계는 페이지와 무관한 전체 값인데 페이지마다 같은 집계를 다시 하게 되고, 기존 응답 모양(`{ items, nextCursor }`)을 바꾼다. 마이페이지가 목록 없이 합계만 필요한 화면도 있다.
- frontend가 목록을 끝까지 받아 합산: 주문이 쌓일수록 요청 수·전송량이 늘고, 합계 규칙(전체·정수·취소 없음)이 화면마다 갈릴 수 있다. 공통 ADR-077이 서버 계산으로 정했다.
- 합계를 컬럼·표로 저장(비정규화): 주문이 추가만 되고 소비자별 행 수가 작아 집계가 충분히 싸다. 저장하면 주문 저장과 같은 트랜잭션에서 갱신해야 하고 어긋날 위험이 생긴다.
- 기간(일·주)별 합계: 공통 ADR-077이 기간 구분 없는 전체 누적으로 정했다.

## 영향
- 바뀌는 것: `virtualorder`(`VirtualOrderController`·`VirtualOrderService`·`VirtualOrderStore`에 `summary`·`summarize`, `dto/VirtualOrderSummaryResponse`), README API 표·구조. 기존 API의 요청·응답은 바뀌지 않는다.
- 수정해야 할 문서: 백엔드 API 명세서 §8(새 API, Confluence는 조승현 님 담당).
- 후속: frontend 마이페이지 "지킨 돈" 연동.

## 확인 필요
- 탈퇴 소비자의 조회: 지금은 주문 목록·상세와 같이 403 `ACCOUNT_WITHDRAWN`이다. 탈퇴 뒤에도 본인 주문 내역을 볼 수 있어야 하는지는 [2026-11-02-virtual-order-lookup.md](2026-11-02-virtual-order-lookup.md)의 미정 항목과 같은 문제이고, 거기서 정하면 이 API도 맞춘다.
- 인덱스: 주문이 많은 소비자에서 합계를 읽으려면 그 소비자의 행을 모두 읽는다(`totalAmount`가 인덱스에 없음). 지금 규모(소비자당 주문 수가 작음)에서는 필요 없다고 보고 바꾸지 않았다. 느려지면 `(consumerId) include (totalAmount)` 커버링 인덱스를 검토한다.
- 공통 ADR-077이 제안 상태다. 확정되면 이 문서의 상태 줄 괄호를 지운다.
