# 가상 주문 품목의 가격 평가는 새 표 priceRating에 한 번만 저장하고, 주문 응답 품목에 productType·priceRating을 더한다

- 상태: 제안
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: 문주현
- 관련: 공통 [ADR-073](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/16482343)(같은 결정의 팀 공통 기록, 제안), Jira ROC-314(후속 프론트 ROC-315, 분포 집계 ROC-317), 요구사항 FR-028, 화면 SCR-012, BR-003, 공통 ADR-004·005·006·009·012, [2026-11-12-virtual-order-item-product.md](2026-11-12-virtual-order-item-product.md) · [2026-11-02-virtual-order-lookup.md](2026-11-02-virtual-order-lookup.md), QA TC-EVT-002(`event.feature`, `price_rating` 이벤트 거절)

## 배경
마이페이지 주문 카드마다 도착한 테스트 상품(upcoming)의 가격 평가(FR-028, SCR-012)를 받는다. 소비자가 비싸다·적당하다·싸다 중 하나를 고르고, 한 번 제출한 평가는 다시 받지 않는다. develop에는 가격 평가를 저장하는 API도 표도 없다.
후속 프론트 작업(ROC-315)은 주문 응답에서 이미 평가한 상품을 알아내 카드에서 숨긴다. 그래서 저장 API와 함께 주문 응답의 품목이 "평가했는지"와 "평가 대상 상품인지"를 알려 줘야 한다.
정해야 했던 것: 어디에 저장하는지, API 모양과 두 번째 제출의 처리, 확인 순서, 주문 응답에 더할 필드, 마이그레이션 번호.

## 결정

### 1. 저장: 새 표 `"priceRating"`(V17)
- 컬럼: `"virtualOrderId"` uuid, `"productId"` uuid, `rating` text not null `check (rating in ('expensive','fair','cheap'))`, `"createdAt"` timestamptz not null default now().
- 기본 키 `("virtualOrderId","productId")`, 외래 키 `("virtualOrderId","productId") → "virtualOrderItem"("virtualOrderId","productId")`. 주문 품목이 지워질 때(주문 삭제 cascade)는 평가가 남지 않도록 `on delete cascade`다(`virtualOrderItem`의 주문 외래 키와 같은 방향).
- `behaviorEvent`에는 넣지 않는다. 행동 이벤트로 `price_rating`을 보내는 요청은 TC-EVT-002대로 계속 거절한다. 이 API도 행동 이벤트를 기록하지 않는다.
- 이름은 camelCase·표 단수형(ADR-004), 종류 값은 text + CHECK·snake_case(ADR-006).

### 2. API: `POST /api/v1/virtual-orders/{virtualOrderId}/price-ratings`
- 본문 `{ "productId": uuid, "rating": "expensive" | "fair" | "cheap" }`. `Idempotency-Key`는 받지 않는다(공통 ADR-012는 가상 주문·진열 요청만 정했다). 헤더를 보내도 읽지 않는다.
- 성공 201 `{ virtualOrderId, productId, rating, createdAt }`. 성공 응답은 감싸지 않는다. `createdAt`은 DB가 정한 저장 시각이다.
- 같은 주문·상품의 두 번째 제출은 값이 같든 다르든 항상 409 `PRICE_RATING_ALREADY_SUBMITTED`이고 `details`에 이미 저장된 `rating`을 담는다(`{ "rating": "expensive" }`). 화면이 네트워크 재시도를 성공처럼 처리할 수 있다.
- 동시 제출은 기본 키로 하나만 저장한다: `insert ... on conflict ("virtualOrderId","productId") do nothing returning "createdAt"`. 0건이면 기존 값을 읽어 409로 답한다. 나중 요청은 먼저 요청의 커밋을 기다린 뒤 건너뛰므로(READ COMMITTED) 읽을 때 행이 보인다.

### 3. 확인 순서(주문 조회와 맞춤)
1. 역할: 기업·운영자 403 `CONSUMER_ONLY`(경로 규칙 `/virtual-orders/**`이 이미 맡는다), 토큰 없음 401 `UNAUTHORIZED`
2. 소비자 상태: 토큰의 소비자 행이 없으면 401 `UNAUTHORIZED`, 탈퇴 403 `ACCOUNT_WITHDRAWN`
3. 입력 형식 400 `INVALID_INPUT`: 경로 `virtualOrderId` 형식, 본문 `productId` 누락·형식, `rating` 누락·허용 값 밖. 틀린 항목을 모두 `details.fields`에 담는다(`[{ field, reason }]`). 본문이 없으면 `productId`·`rating`이 모두 빠진 것으로 본다. 본문이 JSON이 아니면 `fields` 없는 `INVALID_INPUT`이다. 이 경우만은 Spring이 서비스를 부르기 전에 본문을 읽다가 400으로 거절하므로, 소비자 상태(401 `UNAUTHORIZED`·403 `ACCOUNT_WITHDRAWN`)보다 먼저 나간다(역할 403과 토큰 없음 401은 그 앞의 보안 필터가 맡아 그대로 먼저다). `rating`은 대소문자·공백을 바꿔 받지 않는다.
4. 없는 주문 404 `ORDER_NOT_FOUND`
5. 다른 소비자의 주문 403 `FORBIDDEN_ORDER`(`details` 비어 있음). 소유 확인은 주문 품목을 읽기 전이다(ADR-009, `Ownership.requireOrderOwner`).
6. 주문에 없는 상품 404 `ORDER_ITEM_NOT_FOUND`(없는 상품 ID도, 다른 주문에만 있는 상품도 같다)
7. 기존 상품(`productType` existing) 400 `PRICE_RATING_NOT_ALLOWED`. 평가는 테스트 상품(upcoming)만 받는다.
8. 두 번째 제출 409 `PRICE_RATING_ALREADY_SUBMITTED`
- 진열에서 내려간(`productStatus` hidden) 상품이라도 주문 품목이면 평가를 받는다. 주문 카드에는 내려간 상품도 보이기 때문이다.
- 소비자는 항상 토큰의 계정이다. URL·본문의 ID로 소유를 정하지 않는다.
- 새 오류 코드 3개(`ORDER_ITEM_NOT_FOUND`·`PRICE_RATING_NOT_ALLOWED`·`PRICE_RATING_ALREADY_SUBMITTED`)와 문구는 명세 §8에 없는 제안이다. 문구는 화면에 보이는 한국어 문장이다.

### 4. 주문 응답 품목에 두 필드 추가
- 대상: `POST /virtual-orders`(처음 201과 같은 키 재생), `GET /virtual-orders`, `GET /virtual-orders/{virtualOrderId}`. 세 곳의 품목 모양이 같다.
  - `productType`: `existing` | `upcoming`. 장보기 응답과 같은 이름·값이다.
  - `priceRating`: `expensive` | `fair` | `cheap` | `null`. 평가하지 않았으면 `null`이고 키는 남긴다.
- 기존 필드·요청 모양은 바꾸지 않는다(하위 호환). 회사명·브랜드는 넣지 않는다(BR-003).
- 품목 쿼리 하나(`VirtualOrderStore.ORDER_ITEMS_SQL`)에 `p."productType"`과 `left join "priceRating"`을 더한다. 기본 키라 평가는 품목당 많아야 한 행이어서 행이 늘지 않고, 평가하지 않은 품목도 빠지지 않는다. 상세는 품목 쿼리 1번, 목록은 페이지의 품목을 `any(?)`로 1번 읽어 N+1이 없다(ROC-309와 같은 방식). `VirtualOrderItemPriceRatingApiTests`가 JDBC 문장 수로 확인한다.

### 5. 마이그레이션 번호는 V17
develop의 마이그레이션은 V15(ROC-316, 월드컵 기업 전용)와 V16(ROC-303, 대표 이미지 생성 기록)까지다. 작업 시점(2026-11-12)에 마이그레이션을 바꾸는 열린 PR이 없어 바로 다음 번호 V17을 쓴다. 파일 머리 주석에도 적었다. 브랜치를 만든 뒤 V15·V16이 합쳐져 rebase로 올렸고, 번호는 그대로다.

## 고려한 대안
- 행동 이벤트(`behaviorEvent`)로 저장(요구사항 FR-028의 "이벤트로 저장" 문구): 요구사항 문구와 같지만 고르지 않았다.
  - `behaviorEvent`는 대시보드 지표의 유일한 원천이고 `eventType` CHECK가 `impression`·`product_view`·`cart_add`·`virtual_purchase` 네 가지뿐이다. 새 종류를 더하면 지표 쿼리와 이벤트 API 검증이 모두 영향을 받고, `price_rating` 거절을 정한 TC-EVT-002와도 맞지 않는다.
  - `rating` 값을 담을 컬럼이 없고, `virtualOrderId`는 `virtual_purchase`에만 허용된다(CHECK).
  - 이벤트는 브라우저가 만든 `id`로만 중복을 막는다. "주문·상품 한 쌍에 한 번"을 DB 제약으로 막을 수 없어 동시 제출을 하나로 모으기 어렵다.
  - 주문 응답에서 평가 여부를 읽으려면 `behaviorEvent`를 주문·상품으로 찾아야 하는데, 그 조합에는 인덱스도 제약도 없다.
  - 그래서 별도 표로 두었다. FR-028 문구와 다르므로 요구사항 담당자의 확인이 필요하다(영향 절).
- 품목 경로 `POST /virtual-orders/{virtualOrderId}/items/{productId}/price-rating`: 상품 ID가 경로에 있어 본문이 필요 없지만, `price-ratings` 컬렉션 경로와 본문 `productId`로 정했다.
- 같은 값을 다시 보내면 성공(200 또는 201)으로 처리: 값이 다르면 409, 같으면 성공으로 갈리면 화면이 결과를 두 갈래로 다뤄야 한다. 한 번 제출한 평가는 다시 받지 않는다는 요구사항에 맞춰 값과 관계없이 409로 통일하고, 이미 저장된 값을 `details.rating`에 담아 재시도를 성공처럼 다룰 수 있게 했다.
- 평가를 고칠 수 있게(upsert): 요구사항이 한 번 제출한 평가는 다시 받지 않는다고 정했다.
- 마이그레이션 번호 V15·V16 사용: 이미 develop에 있는 번호라 쓸 수 없다.

## 영향
- 바뀌는 것
  - 새 API 1개 `POST /virtual-orders/{virtualOrderId}/price-ratings`, 새 오류 코드 3개, 새 표 `"priceRating"`(V17), 주문 응답 품목의 `productType`·`priceRating`(세 응답).
  - 코드: `pricerating` 패키지(`PriceRatingController`·`PriceRatingService`·`PriceRatingRequest`·`PriceRatingStore`·`PriceRatingResponse`), `VirtualOrderStore.ORDER_ITEMS_SQL`·`VirtualOrderResponse.Item`. 경로 역할 규칙은 `/virtual-orders/**`이 이미 소비자 전용이라 바꾸지 않았다.
  - 같은 `Idempotency-Key` 재생은 저장한 주문으로 응답을 다시 만들므로, 처음 201 이후에 평가를 제출하면 재생 본문의 `priceRating`이 처음과 다를 수 있다. ROC-309의 `productStatus`·`imageUrl`과 같은 예외다.
  - 주문을 지우면(cascade) 그 주문의 평가도 함께 지워진다. 지금 주문을 지우는 API는 없다.
  - `PriceRatingService`는 INSERT가 건너뛰어졌는데 기존 평가 행이 없으면 `IllegalStateException`(500)으로 남긴다. 평가를 지우거나 고치는 경로, 그리고 주문·주문 품목을 지우는 경로가 없다는 위 사실에 기댄 가정이다. 이 중 하나를 만들면 이 분기(409 대신 재시도 또는 다시 저장)를 다시 정해야 한다.
- 배포 주의
  - V17은 새 표만 만들어 기존 행·잠금 문제가 없고, 옛 인스턴스는 이 표를 읽거나 쓰지 않아 함께 떠 있어도 실패하지 않는다.
  - V15·V16 뒤 바로 다음 번호라 번호 순서 문제는 없다.
- 수정해야 할 문서
  - 백엔드 API 명세서 §8: 새 API(요청·응답·확인 순서·오류 3개), 주문 응답 품목의 `productType`·`priceRating`. §9: 가격 평가를 행동 이벤트로 받지 않는다는 점. §14: 결정 필요 항목 갱신. 데이터 스키마: `priceRating` 표.
  - 요구사항 FR-028의 "이벤트로 저장" 문구를 별도 표 저장으로 맞춘다.
  - 공통 ADR: 새 표, 주문 응답 필드, 두 번째 제출 409와 `details.rating`은 다른 파트에 영향을 주므로 공통 [ADR-073](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/16482343)(2026-11-12, 제안)으로 기록했다. 프론트(ROC-315)가 이 계약을 쓰고, 분포 집계(ROC-317)가 이 표를 읽는다.
  - 이 저장소의 `2026-10-29-confluence-spec-gaps.md`에 행을 더하고, `docs/db-schema.html`에 `priceRating` 표를 더했다(README 규칙: 마이그레이션을 추가하면 이 페이지도 함께 고친다).
- 후속 작업: 프론트 ROC-315(평가한 상품 숨기기), QA의 FR-028 TC·`.feature` 추가(지금은 `PriceRatingApiTests`가 통합 테스트로 확인한다).
