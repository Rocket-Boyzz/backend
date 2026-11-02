# 가상 주문 API는 주문 저장만 하고, orderNo는 KST 날짜별 순번을 advisory lock으로 만든다

- 상태: 확정(일부 대체됨 → 2026-10-29-virtual-order-purchase-event.md: 구현의 `product` 읽기 컬럼에 `categoryId` 추가, 구매 이벤트 기록 구현; 2026-10-30-virtual-order-limits.md: `items` 상한 50개, 합계 long·bigint, 상품 조회 `= any(?)`; [2026-11-02-virtual-order-idempotency.md](2026-11-02-virtual-order-idempotency.md): Idempotency-Key 필수·같은 키 재생, 검사 순서, `PRODUCT_NOT_LISTED` `details.productIds`)
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-112(선행 ROC-111, 후속 ROC-126·ROC-128·ROC-117), Confluence 백엔드 API 명세서 §8·§9·§14 · 데이터 스키마 `virtualOrder`·`virtualOrderItem` · 공통 ADR-012·ADR-015·ADR-028 · FR-026 · BR-001, `2026-10-29-role-access-rules.md`, `2026-10-29-product-review-submit-approve.md`

## 배경
API 명세서 §8 [초안]은 `POST /virtual-orders`의 요청·응답과 오류 3개(`PRODUCT_NOT_LISTED`·`INVALID_QUANTITY`·`CONSUMER_ONLY`)만 정했다.
구매 이벤트를 주문 API가 기록할지(§14, ADR-015 미정), `orderNo` 생성 규칙, 없는 상품·본문 형식 오류·탈퇴 계정의 처리는 문서에 없다.
Jira는 중복 요청·내려간 상품 처리(ROC-126)와 주문 조회(ROC-128)를 후속 Task로 나눴고, Idempotency·권한 코드는 ROC-114·ROC-110에서 들어왔다.

## 결정
- 범위: ROC-112는 주문 저장만 한다. `virtualOrder` 1행과 항목마다 `virtualOrderItem` 1행(주문 당시 `productName`·`presentedPrice`)을 한 트랜잭션에 넣는다. 가격·합계는 진열 중인 `product.price`로 서버가 계산하고, 주문자는 토큰의 계정이다. 실제 결제·외부 호출은 없다(BR-001).
- 구매 이벤트: ROC-112는 `behaviorEvent`를 쓰지 않는다. 공통 ADR-028(제안)에 따라 ROC-117에서 이 API가 주문을 저장하는 같은 트랜잭션에서 품목마다 `virtual_purchase` 이벤트를 1건씩 기록한다. 브라우저는 `virtual_purchase`를 `POST /events`로 보내지 않는다.
- Idempotency-Key: ROC-126에서 `IdempotencyService`(`VIRTUAL_ORDER`)로 연결한다. 그 전까지 헤더를 읽지 않는다.
  - ROC-126에서 구현(헤더 필수): [2026-11-02-virtual-order-idempotency.md](2026-11-02-virtual-order-idempotency.md)
- `orderNo`: `yyyyMMdd-NNNNNN`. 날짜는 한국 시간(Asia/Seoul), 순번은 그날 000001부터.
  - 시퀀스·카운터 표 없이, 트랜잭션 안에서 `pg_advisory_xact_lock(hashtext('virtualOrder.orderNo'), yyyyMMdd)`로 줄 세운 뒤 그날 `max("orderNo") + 1`을 쓴다(`"orderNo" between 'yyyyMMdd-000000' and 'yyyyMMdd-999999'`, UNIQUE 인덱스 사용).
  - 롤백된 주문의 번호는 다음 주문이 다시 쓴다. 하루 999,999건을 넘으면 500.
  - `createdAt`은 잠금 전에 서버 시계(`Instant.now()`, 마이크로초)로 정하고 그 값으로 orderNo 날짜를 정한다. 동시 주문에서 orderNo 순서와 createdAt 순서가 뒤집힐 수 있지만, 둘의 KST 날짜는 항상 같다. 팀의 다른 API(잠금 뒤 `clock_timestamp()`)와 다른 점은 의도한 차이다.
- 오류(공통 오류 형식):

  | 경우 | 응답 |
  |---|---|
  | 비회원 | 401 `UNAUTHORIZED` |
  | 기업·운영자 | 403 `CONSUMER_ONLY`(경로 규칙). 서비스의 이중 확인은 `Ownership.requireConsumer` → 403 `FORBIDDEN` |
  | 토큰의 소비자 행이 없음 | 401 `UNAUTHORIZED`(TokenRefreshService와 같음) |
  | 탈퇴한 소비자 | 403 `ACCOUNT_WITHDRAWN` |
  | 본문 형식 오류 | 400 `INVALID_INPUT`, `details.fields` = `[{ field, reason }]`(모두 모아 한 번에) |
  | 수량이 1~99 밖(형식은 맞음) | 400 `INVALID_QUANTITY` "수량은 1개부터 99개까지 주문할 수 있습니다.", `details: {}` |
  | 없거나 `status`가 `listed`가 아닌 상품이 하나라도 있음 | 400 `PRODUCT_NOT_LISTED` "진열 중이 아닌 상품입니다.", `details: {}` |

  - 검사 순서: 역할 → 소비자 상태 → `INVALID_INPUT` → `INVALID_QUANTITY` → `PRODUCT_NOT_LISTED`. 오류가 나면 아무것도 저장하지 않는다.
    - ROC-126에서 대체: 역할 → 소비자 상태 → 헤더 → 같은 키 재생 → `INVALID_INPUT` → `INVALID_QUANTITY` → `PRODUCT_NOT_LISTED`, `PRODUCT_NOT_LISTED`는 `details.productIds`([2026-11-02-virtual-order-idempotency.md](2026-11-02-virtual-order-idempotency.md))
  - `INVALID_INPUT` 경우: `purchasePath` 없음 또는 `cart`·`direct`가 아님(대소문자 구분), `items` 없음·빈 배열, 항목 `null`, `productId` 없음·8-4-4-4-12 16진수 형식이 아님, 같은 `productId` 두 번(대소문자 무시, 합치지 않고 거부), `quantity` 없음·JSON 정수가 아님(`1.5`, `"2"`, `2.0`), `payLabel` 50자 초과(코드 포인트 기준).
  - `items` 개수 상한은 두지 않는다. `payLabel`은 선택이고, 없으면 NULL. 빈 문자열·공백은 그대로 저장한다.
- 응답: 201, 본문은 명세 §8의 7개 필드(`id`, `orderNo`, `purchasePath`, `totalAmount`, `payLabel`, `items[{productId, productName, presentedPrice, quantity}]`, `createdAt`). `Location` 헤더는 넣지 않는다.
- 구현: 새 패키지 `virtualorder`. 열린 PR과 겹치지 않도록 `product.Product` 엔티티 대신 JDBC로 `product`의 `id, name, price`만 읽고, 마이그레이션은 추가하지 않는다(표는 V1).

## 고려한 대안
- ROC-112에서 바로 `behaviorEvent`도 기록: 공통 ADR-028이 주문 API 기록으로 정했지만, 구현은 ROC-112·ROC-115 병합 뒤 ROC-117에서 하기로 해서 이번 범위에서 제외.
- orderNo를 DB 시퀀스·날짜별 카운터 표로: 마이그레이션이 필요하고, 당시 V2 번호를 다른 브랜치가 쓰고 있어 제외.
- orderNo를 KST 날짜 + 무작위 6자리: 잠금은 없지만 번호 순서가 없어 제외.
- 날짜를 UTC로: 한국 시간 오전 9시 전 주문이 전날 날짜가 되어 제외.
- 잠금 뒤 `clock_timestamp()`로 시각을 정함: 다른 API와 시계를 맞출 수 있지만, 잠금 키가 날짜라 자정 근처에 잠근 날짜와 시각의 날짜가 달라진다. 고정 키 하나로 잠가야 해서 지금은 하지 않음. orderNo는 화면 표시용이고 지표는 `behaviorEvent`를 쓰므로 영향이 작다.
- 없는 상품은 404, hidden만 400: 명세는 "진열되지 않은 상품" 하나로 정해 두 경우를 나누지 않음. 409로 바꿀지는 ROC-126에서 다룬다.
- 같은 상품을 수량 합산: 요청 오류를 숨기고 99 초과 처리가 생겨 거부로 정함.

## 영향
- 바뀌는 것: `POST /api/v1/virtual-orders` 추가, `ErrorCode`에 `PRODUCT_NOT_LISTED`·`INVALID_QUANTITY` 추가
- 수정해야 할 문서: Confluence 백엔드 API 명세서 §8(orderNo 규칙, `INVALID_INPUT`·`ACCOUNT_WITHDRAWN` 오류 행, 검사 순서), §9·§14(구매 이벤트는 주문 API가 기록, 공통 ADR-028). `2026-10-29-confluence-spec-gaps.md` 목록에 §8 항목 추가(이 브랜치 병합 뒤)
- 후속 작업
  - ROC-126: Idempotency-Key 연결. `product-review-submit-approve`의 순서대로 본문·상품 검사를 `execute` action 안으로 옮겨, 상품을 내린 뒤에도 같은 키 재요청이 처음 응답을 재생하게 한다. 상품 행 잠금이 필요하면 `execute` 전에 잡는다.
  - ROC-128: 주문 조회. 응답 항목은 이 API의 성공 응답과 같다.
  - ROC-117: 공통 ADR-028에 따라 주문 저장과 같은 트랜잭션에서 품목마다 `virtual_purchase` 이벤트 기록

## 확인 필요
- `PRODUCT_NOT_LISTED`·`INVALID_QUANTITY`에서 어느 항목이 문제인지 `details`로 알려 줄지(프론트 장바구니 화면)
- `items` 개수 상한. 상한이 없어 매우 많은 항목이나 매우 큰 단가는 500이 날 수 있다(합계 int 초과, 바인드 변수 65,535개 초과)
- 빈 `payLabel`을 NULL로 바꿀지
