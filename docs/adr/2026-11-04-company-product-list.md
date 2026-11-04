# 자사 상품 목록: GET /company/products, listedAt·id 내림차순 keyset, 진열 중·내린 상품 한 목록, 정지 기업 403

- 상태: 확정
- 날짜: 2026-11-04
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-194(선행 ROC-131·178), Confluence 백엔드 API 명세서 §7(자사 상품 목록)·§13 · 공통 ADR-009·ADR-023(카테고리 3단계, 제안)·ADR-040 §1(자사 상품 목록 응답 필드)·ADR-041(중량, 미정) · FR-048, `2026-11-02-product-hide.md`(이 ADR이 "후속" 항목을 이어받음), `2026-11-02-product-hidden-at.md`, `2026-10-29-shopping-product-api.md`·`2026-10-29-product-draft-api.md`(임시 페이지네이션), `2026-10-29-role-access-rules.md`, `2026-10-29-confluence-spec-gaps.md`

## 배경
기업이 자사 상품(진열 중·내림)을 한눈에 보는 목록이 없었다. ROC-131(상품 내리기)은 `GET /company/products`를 "후속 작업"으로 남겼다(`2026-11-02-product-hide.md` 범위 밖).
API 명세서 §7 원문은 "목록 항목: 위 응답(PATCH)과 같은 필드. status는 listed·hidden"뿐이고, 정렬·페이지네이션·오류·카테고리 이름·이미지 주소는 정하지 않았다. 공통 ADR-040 §1이 항목 필드를 정했다.
기존 상품은 `companyId`가 NULL이고, 검토 중·반려 등록 건은 `product` 행이 없으므로(테스트 상품은 운영자 승인 때 행이 생긴다) 목록의 원천은 `product` 행뿐이다.

## 결정

### 요청·응답 `GET /api/v1/company/products?cursor=&size=`
- 기업만 부른다. 경로 규칙 `/company/**`가 이미 기업이 아닌 계정을 403 `FORBIDDEN`, 토큰이 없으면 401 `UNAUTHORIZED`로 막는다(테스트로 확인만 하고 규칙은 바꾸지 않았다).
- 기업은 토큰의 계정 ID로만 정한다. 경로·쿼리·본문에 기업 ID를 받지 않는다(ADR-009, §13). 다른 기업의 상품과 기업과 연결되지 않은 기존 상품(`companyId` NULL)은 조회 조건에서 빠진다.
- 응답 200 `{ items, nextCursor }`. 상품이 없으면 `{ items: [], nextCursor: null }`.
- 항목 필드(공통 ADR-040 §1) 아홉 개:

| 필드 | 값 |
|---|---|
| `id` | 상품 ID(UUID 문자열) |
| `name` | 상품명 |
| `price` | 원 단위 정수 |
| `status` | `listed` 또는 `hidden` |
| `listedAt` | 처음 진열된 시각(ISO 8601 UTC). 내려도 바뀌지 않는다 |
| `productDraftId` | 이 상품을 만든 등록 건 ID. `productDraft.productId`(유일)로 조인 |
| `hiddenAt` | 내린 시각(ISO 8601 UTC). 진열 중이면 `null`(키는 빼지 않는다). `product."hiddenAt"`(V6) |
| `categoryPath` | 대분류 > 중분류 > 소분류 이름을 `" > "`로 이은 문자열. 예 `"가공식품 > 라면/면류 > 비빔면"` |
| `mainImageUrl` | 대표 이미지(`product.mainProductImageId`)의 공개 주소. `rocket.storage.public-base-url` + "/" + `storageKey`(`ImageStorage.publicUrl`, 운영자 심사 상세 `mainProductImage.url`과 같은 규칙) |

- 전체 중량(`totalAmount`·`amountUnit`)은 싣지 않는다(공통 ADR-041 미정).
- 진열 중과 내린 상품이 같은 목록에 섞여 나온다. 상태 필터(`status` 파라미터)는 만들지 않았고, 보내도 무시한다.

### 정렬·페이지네이션
- 정렬: `listedAt` 내림차순, 같으면 `id` 내림차순. 장보기 목록과 같은 규칙이다. 내린 상품도 같은 기준으로 섞인다(내린 시각으로 따로 정렬하지 않는다).
- 페이지네이션은 기존 임시 규칙(`2026-10-29-product-draft-api.md`, `2026-10-29-shopping-product-api.md`)을 그대로 쓴다.
  - `size`: 기본 20, 1~100 정수. 빈 문자열은 생략과 같다.
  - `cursor`: 마지막 항목의 `{"listedAt":"<ISO 8601 UTC>","id":"<uuid>"}`를 base64url(패딩 없음)로 감싼 불투명 문자열. 그 위치 뒤부터 읽는다(keyset). 빈 문자열은 생략과 같다.
  - 마지막 페이지면 `nextCursor`는 `null`이다(한 행 더 읽어 판단).
  - 해석할 수 없는 `cursor`, 범위 밖이거나 정수가 아닌 `size`는 400 `INVALID_INPUT`이고 틀린 항목을 모두 `details.fields`(`{ field, reason }`)에 담는다.
- 커서 클래스는 새로 만들지 않고 `shopping.persistence.ShoppingProductCursor`를 그대로 쓴다. 정렬 키가 (listedAt, id)로 같아 인코딩·해석·범위 검사가 똑같기 때문이다. 커서 해석 코드를 세 번째로 복사하지 않기 위해서이고, 클래스 주석에 이 사용처를 적었다. 다른 목록의 커서 클래스와 합치는 일은 ROC-14(공통 페이지네이션 규칙)로 남긴다.
- `cursor`·`size` 검사 코드(문자열 파싱·`details.fields` 만들기)는 장보기 서비스에서 가져오지 않고 새 서비스에 같은 모양으로 두었다. 두 곳 모두 private이고 기존 서비스(등록 건·가상 주문·심사 목록)도 같은 방식으로 각자 두고 있어, 이번에 공용 유틸로 합치는 리팩터링은 하지 않았다.

### 확인 순서
1. 기업이 아님: 403 `FORBIDDEN`(경로 규칙), 토큰 없음: 401 `UNAUTHORIZED`
2. 토큰의 기업 계정이 DB에 없음: 401 `UNAUTHORIZED`(토큰 갱신 `TokenRefreshService`와 같은 처리)
3. 기업이 정지(`company.status = 'suspended'`): 403 `ACCOUNT_SUSPENDED`(로그인·토큰 갱신과 같은 코드·메시지)
4. `cursor`·`size` 형식 오류: 400 `INVALID_INPUT`
- 정지 확인이 입력 검증보다 먼저라, 정지 기업은 잘못된 `size`를 보내도 403이다. 정지 기업의 남은 accessToken은 만료까지 유효하므로(JWT만 쓰는 구조) 목록은 요청마다 기업 상태를 확인한다.
- 이 검사는 **목록 API에만** 넣었다. 내리기(`PATCH /company/products/{productId}`)·등록 건·대시보드 등 다른 기업 API는 그대로다(아래 "확인 필요").

### `categoryPath` 처리
- 상품이 붙은 카테고리에서 부모, 부모의 부모까지 두 단계를 조인(`left join`)해 대 > 중 > 소 순서로 잇고, 없는 상위 단계는 건너뛴다(`concat_ws(' > ', 대, 중, 소)`).
- 근거: 카테고리는 대분류(depth 1) → 중분류(2) → 소분류(3) 3단 트리이고(ADR-023, `Category` 엔티티 주석, 스키마 주석), 수정본·승인된 상품의 `categoryId`는 세부 카테고리(depth 3)여야 한다(등록 건 API가 검사). 그러나 스키마는 `product.categoryId`가 depth 3인지 강제하지 않고(depth CHECK는 1~3과 "depth 1이면 부모 없음"만 본다), 운영자가 적재하는 기존 상품은 그 검사를 거치지 않는다(`2026-11-02-shopping-search.md`가 같은 이유로 재귀로 하위를 모은다). 기업의 테스트 상품은 승인 경로로만 생겨 대부분 depth 3이지만, 상위 단계에 붙어 있어도 오류 없이 있는 단계까지만(`"음료 > 탄산"`, `"음료"`) 돌려준다.
- 재귀 대신 고정 두 번의 조인을 쓴 이유: 트리 깊이가 3단계로 정해져 있고, 한 번의 쿼리에 고정 비용으로 끝난다. 트리가 3단계를 넘으면(ADR-023·ADR-032 마이그레이션으로 모양이 바뀌면) 맨 위 단계가 빠지므로 그때 이 조인을 고친다.
- 카테고리 이름은 저장값 그대로이고(표시용 이름은 ADR-032 미정) 이름 안의 `" > "`는 이스케이프하지 않는다.

### 조회 방식·성능
- 상품 → 대표 이미지(`productImage`)·카테고리(3단)·등록 건(`productDraft`)을 조인한 SQL 한 번으로 읽는다. 상품마다 따로 조회하지 않는다(N+1 없음). 조회 전용 JDBC(`CompanyProductListQuery`)로 장보기 목록과 같은 방식이다.
- 인덱스: 추가하지 않았다(마이그레이션 없음). 조건 `product."companyId" = ?`에는 V1의 `product_companyId_idx`가 이미 있고, 정렬 키 `(listedAt desc, id desc)`는 기업 한 곳의 상품 수(기업이 등록해 승인받은 테스트 상품, 많아야 수십~수백 건)만큼만 메모리에서 정렬한다. 조인 대상은 모두 기본 키(`productImage.id`·`category.id`)나 유일 인덱스(`productDraft.productId`)로 찾는다. 이 목록은 대시보드 지표 API의 3초 기준 대상이 아니고 페이지마다 최대 101행만 읽는다.
  - `(companyId, listedAt desc, id desc)` 복합 인덱스는 한 기업의 상품이 수천 건 이상이 되고 응답 시간이 문제가 될 때 추가한다. 그때는 마이그레이션과 README·`2026-10-29-confluence-spec-gaps.md`의 스키마 항목을 함께 고친다.
  - 장보기 목록 ADR의 "keyset 정렬에 맞는 인덱스가 없다" 메모는 전체 진열 상품(기업 구분 없음)을 훑는 쿼리의 문제라 이 목록과 별개로 남는다.

### PATCH 응답과의 차이
- 내리기 응답은 `{ id, name, price, status, listedAt, productDraftId }` 여섯 필드이고 `hiddenAt`이 없다(ROC-131). 이 목록 항목은 여기에 `hiddenAt`·`categoryPath`·`mainImageUrl`이 더해진 아홉 필드다. §7 원문의 "위 응답(PATCH)과 같은 필드"와 달라지며, 명세에 이 차이를 반영해야 한다.
- 내리기 응답(`CompanyProductResponse`)은 이번에 바꾸지 않았다. 프론트는 PATCH 뒤 `hiddenAt`이 필요하면 목록을 다시 읽는다.

## 고려한 대안
- 상태 필터(`status=listed|hidden`) 추가: 사용자가 이번 범위에서 제외했다. 필요해지면 `cursor`·`size`와 같은 방식으로 검사 항목을 더한다.
- 내린 상품을 `hiddenAt` 내림차순으로 따로 정렬하거나 진열 중과 내린 상품을 구역으로 나누기: 장보기 목록과 같은 정렬 하나로 단순하게 두고 화면이 `status`로 구분한다.
- `ShoppingProductCursor`를 `ProductDraftCursor`와 함께 공용 클래스로 합치기: 두 클래스는 키 이름(`updatedAt`·`listedAt`)만 다르다. 합치려면 기존 두 API의 코드와 테스트를 건드리게 되어 이번 범위를 넘고, ROC-14에서 공통 규칙이 정해지면 한꺼번에 한다.
- `categoryPath`를 재귀 CTE로 만들기: 트리 깊이가 몇 단계든 받지만 상품마다 서브쿼리가 필요해 복잡하다. 3단계로 정해진 구조에는 고정 조인이 단순하고 빠르다.
- `CompanyProductService`에 목록 메서드를 더하기: 그 서비스는 내리기용 행 잠금·본문 검사를 다루고 생성자 의존이 달라 새 `CompanyProductListService`로 나눴다.
- 정지 확인을 모든 기업 API에 넣기: 사용자가 목록 API에만 넣기로 했다. 다른 API는 범위 밖이다.
- 기업 계정이 DB에 없을 때 404·빈 목록: 토큰 갱신과 같이 401로 처리해 "계정이 없는 토큰"을 같은 방식으로 다룬다.
- 복합 인덱스 `(companyId, listedAt desc, id desc)`를 지금 추가: 위 "조회 방식·성능"의 이유로 이번에는 하지 않았다.

## 영향
- 바뀌는 것: backend `product`(`CompanyProductController`에 `GET` 추가, 새 `CompanyProductListService`·`CompanyProductListQuery`·`CompanyProductListItem`·`CompanyProductListResponse`), `ShoppingProductCursor` 주석, 테스트(`CompanyProductListApiTests`), README, `2026-10-29-confluence-spec-gaps.md`.
- 바꾸지 않은 것: 마이그레이션, `CompanyProductResponse`(내리기 응답), `CompanyProductService`, 경로 규칙, 내리기 등 다른 기업 API, 기존 ADR 본문(`2026-11-02-product-hide.md`의 "후속" 항목 포함. 이 ADR이 그 후속 작업을 이어받는다).
- frontend: 상품 관리 화면이 `GET /company/products`로 자사 상품 목록을 그린다. 응답 `nextCursor`가 `null`이 아니면 그 값을 그대로 다음 요청의 `cursor`로 보낸다. 403 `ACCOUNT_SUSPENDED`는 정지 안내 화면으로 보낸다. `status`로 진열 중·내림을 구분하고 `hiddenAt`은 내린 상품에만 있다.
- 수정해야 할 문서: 백엔드 API 명세서 §7(목록 파라미터·필드·정렬·오류, PATCH 응답과 필드가 다름), 공통 ADR-040 §1 확정 여부. `2026-10-29-confluence-spec-gaps.md`에 한 줄 추가했다. Confluence 반영은 메인이 따로 한다.

## 확인 필요
- 정지 기업의 다른 기업 API: 내리기(`PATCH /company/products/{productId}`)·등록 건·대시보드·AI 인사이트 등은 기업 상태를 보지 않는다. 정지 기업이 남은 accessToken으로 내리기를 할 수 있는지(`2026-11-02-product-hide.md` "정지 기업의 상품"과 같은 질문)는 여전히 정해지지 않았다. 정하면 `Ownership`처럼 공통으로 넣을지 API마다 넣을지도 함께 정한다.
- 공통 ADR-040 §1·ADR-023: 이 ADR은 메인이 전달한 요약(필드 아홉 개, 3단계)과 저장소의 카테고리 ADR·스키마를 기준으로 했다. Confluence 원문에서 `categoryPath` 구분자(`" > "`)·필드 이름이 달라지면 응답을 고친다. ADR-023이 4단계(봉지라면·컵라면)를 소분류로 올리면서 트리 모양이 바뀌면 `categoryPath` 조인을 다시 본다.
- 오류 코드·메시지(`ACCOUNT_SUSPENDED` 재사용, `INVALID_INPUT` 필드 사유)는 ROC-14(공통 오류 코드·페이지네이션)에서 확정한다. 커서 형식도 임시다.
- 복합 인덱스: 한 기업의 상품 수가 수천 건을 넘거나 목록 응답이 느려지면 `(companyId, listedAt desc, id desc)`를 추가한다.
- 진열 중 상품과 내린 상품을 구분해 보여 줄 때 프론트가 상태별 건수나 필터가 필요한지는 프론트 요청이 오면 정한다(지금은 상태 필터 없음).
