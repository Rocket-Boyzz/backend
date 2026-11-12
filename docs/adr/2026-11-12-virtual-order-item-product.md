# 가상 주문 품목의 대표 이미지 주소·진열 상태는 주문 당시가 아니라 지금 상품 값을 조인해 준다

- 상태: 확정
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-309(프론트 ROC-296), 공통 ADR-071(제안) 결정 8, FR-049, BR-003, [2026-11-02-virtual-order-lookup.md](2026-11-02-virtual-order-lookup.md) · [2026-11-02-virtual-order-idempotency.md](2026-11-02-virtual-order-idempotency.md) · [2026-10-29-product-image-upload.md](2026-10-29-product-image-upload.md)

## 배경
마이페이지 주문 카드가 품목마다 상품 이미지를 보여 주고, 내려간 상품은 상세 이동을 막아야 한다(ROC-296). 가상 주문 품목에는 `productId`·`productName`·`presentedPrice`·`quantity`만 있어 프론트가 상품마다 따로 조회해야 했다.
공통 ADR-071 결정 8과 ROC-309는 품목에 지금 대표 이미지 주소(`imageUrl`)와 지금 진열 상태(`productStatus`)를 더하고, 주문 당시 이미지로 고정하지 않는다(`virtualOrderItem`에 컬럼 추가 없음)고 정했다.

## 결정
- 품목(`items[]`)에 `imageUrl`·`productStatus`를 더한다. 대상은 같은 품목 모양을 쓰는 응답 모두: `POST /virtual-orders`(처음 201과 같은 키 재생), `GET /virtual-orders`, `GET /virtual-orders/{virtualOrderId}`. 기존 필드·요청 모양은 그대로다.
  - `imageUrl`: `product."mainProductImageId"` → `"productImage"."storageKey"`를 `ImageStorage.publicUrl`로 바꾼 주소. 장보기 상품 목록·상세의 `imageUrl`과 같은 규칙이다. 대표 이미지가 없으면 `null`(지금 스키마는 not null 외래 키라 생기지 않지만, 품목이 빠지지 않게 이미지는 left join).
  - `productStatus`: `product.status` 값 그대로(`listed`·`hidden`). 내려간 상품도 이미지 주소를 준다.
- 상품명·제시 가격·수량은 그대로 주문 당시 스냅샷(`virtualOrderItem`)이다. 지금 값을 따르는 것은 두 필드뿐이다.
- 품목을 읽는 쿼리 하나(`VirtualOrderStore.ORDER_ITEMS_SQL`)에 `product`·`"productImage"`를 조인한다. 상세는 품목 쿼리 1번, 목록은 페이지의 품목을 `any(?)`로 1번 읽어 품목 수와 쿼리 수가 무관하다(N+1 없음). `VirtualOrderItemProductApiTests`가 JDBC 문장 수로 확인한다.
- 회사명·브랜드는 넣지 않는다(BR-003).

## 이유
- 주문 당시 이미지를 고정하려면 `virtualOrderItem`에 컬럼과 마이그레이션이 필요하고, 화면 목적(무엇을 샀는지 알아보기·내려간 상품 이동 막기)에는 지금 이미지로 충분하다. 공통 ADR-071 결정 8을 따른다.
- 진열 상태는 이동 가능 여부라 지금 값이어야 뜻이 있다.
- 프론트가 품목마다 상품을 조회하지 않고, 서버도 품목마다 따로 읽지 않도록 조인 한 번으로 읽는다. `virtualOrderItem.productId`는 `product` 외래 키라 inner join으로 품목이 빠지지 않는다.

## 영향
- 같은 키 재생은 저장한 주문으로 응답을 다시 만들므로, 주문 뒤 상품을 내리거나 대표 이미지를 바꾸면 재생 본문의 `productStatus`·`imageUrl`이 처음 201과 다를 수 있다. 나머지 필드는 처음 응답과 같다(ROC-126 "처음 본문 재생"의 예외로 둔다).
- 대표 이미지를 바꾸면 지난 주문 카드의 이미지도 바뀐다.
- 백엔드 API 명세서 §8 가상 주문 절에 두 필드 추가가 필요하다(`2026-10-29-confluence-spec-gaps.md`).
