# 공개 상품 목록·상세 API: 노출 범위, 필터, 임시 페이지네이션, 조회 전용 구현

- 상태: 일부 대체됨(categoryId 하위 카테고리 포함, keyword 상품명 검색·50자 상한 → [2026-11-02-shopping-search.md](2026-11-02-shopping-search.md))
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-111(관련 ROC-113·ROC-114·ROC-110·ROC-121·ROC-14), Confluence 백엔드 API 명세서 §3·§8 · 데이터 스키마 product · BR-003 · FR-018, `2026-10-28-unlisted-http-status.md`, ROC-113 `2026-10-29-product-draft-api.md`(PR #47), ROC-114 `2026-10-29-product-review-submit-approve.md`(PR #49), ROC-110 `2026-10-29-role-access-rules.md`(PR #46)

## 배경
API 명세서 §8 [초안]은 장보기 상품 목록(`GET /products`, 쿼리 `categoryId`·`keyword`·`cursor`·`size`)과 상세(`GET /products/{productId}`)의 응답 필드, `product.status = 'listed'`인 상품만 돌려준다는 것, 없거나 진열 중이 아니면 404 `PRODUCT_NOT_FOUND`라는 것만 정했다.
명세는 페이지 크기·정렬·커서 형식, 카테고리 필터가 하위 카테고리를 포함하는지, 키워드 검색 방식, 잘못된 파라미터의 오류, 이미지 주소를 정하지 않았다.
같은 시기에 열린 PR #46(역할 규칙)·#47(등록 건, 임시 페이지네이션)·#48(이미지 업로드)·#49(진열 상품 엔티티)와 겹치지 않게 구현해야 했다.

## 결정
- 응답
  - 목록 `{ items: [{ id, productType, categoryId, name, price, unitLabel, imageUrl }], nextCursor }`
  - 상세는 목록 항목 필드에 `description`을 더한 8개 필드다.
  - `imageUrl`은 필드만 두고 값은 항상 `null`이다. 이미지 주소 생성 규칙은 #48(ROC-121)이 병합된 뒤 붙인다.
    - 처리됨(#48 병합 뒤): 대표 이미지(`product.mainProductImageId` → `productImage.storageKey`)의 공개 주소 `rocket.storage.public-base-url` + "/" + storageKey로 채운다(ROC-121 `2026-10-29-product-image-upload.md` 규칙). 이미지 업로드 응답과 같은 `ImageStorage.publicUrl`을 쓰고, 주소는 DB에 두지 않고 응답할 때 만든다.
- 노출 범위는 `product.status = 'listed'` 하나만 본다.
  - `category.isOpen`과 기업 정지(`company.status = 'suspended'`)는 보지 않는다.
  - 운영자도 소비자와 같은 결과를 받는다(hidden 상품은 운영자에게도 404).
  - 기업이 상품을 내리는 API와 내린 상품의 이벤트·주문 차단은 ROC-131: `docs/adr/2026-11-02-product-hide.md`
  - 소비자 응답에 `companyId`·회사명을 넣지 않는다. ROC-114 ADR(PR #49, 미병합)의 규칙을 따른다: "공개 상품 API(ROC-111)는 product.status = 'listed'인 상품만 돌려주고, 소비자 응답에 companyId·회사명을 넣지 않는다."
- 상세: 없는 상품과 hidden 상품을 구분하지 않고 404 `PRODUCT_NOT_FOUND`로 응답한다(`ErrorCode`에 추가). 형식이 틀린 `productId`(UUID가 아님)는 404가 아니라 지금처럼 400 `INVALID_INPUT`(`details` 없음)이다.
- 페이지네이션은 ROC-113의 임시 규칙(`2026-10-29-product-draft-api.md`)을 그대로 쓴다.
  - `size`: 기본 20, 1~100 정수. 빈 문자열은 생략과 같다.
  - `cursor`: 마지막 항목의 `{"listedAt":"<ISO 8601 UTC>","id":"<uuid>"}`를 base64url(패딩 없음)로 감싼 불투명 문자열. 그 위치 뒤부터 읽는다(keyset). 커서 시각이 연도 1~9999 밖이거나 마이크로초보다 정밀하면 해석할 수 없는 커서로 본다.
  - 마지막 페이지면 `nextCursor`는 `null`이다(한 행 더 읽어 판단).
  - #47과 충돌하지 않게 공용 클래스를 만들지 않고 `shopping` 패키지 안에 `ShoppingProductCursor`를 따로 두었다.
- 정렬: `listedAt` 내림차순, 같으면 `id` 내림차순.
- `categoryId`: 그 카테고리와 정확히 같은 상품만 돌려준다. 하위 카테고리는 포함하지 않는다. int 범위 정수면 형식이 맞는 것으로 보고, 없는 카테고리는 빈 목록이다.
  - ROC-125에서 대체: 하위 카테고리를 포함한다. [2026-11-02-shopping-search.md](2026-11-02-shopping-search.md)
- `keyword`
  - ROC-125에서 대체: 상품명(`product.name`)도 검색하고 50자(코드 포인트) 상한을 둔다. [2026-11-02-shopping-search.md](2026-11-02-shopping-search.md)
  - `keywords` 배열 원소 중 하나라도 검색어를 포함하면(부분 일치) 돌려준다. 상품명은 검색하지 않는다.
  - 대소문자를 구분하지 않는다(ILIKE).
  - 앞뒤 공백을 지우고, 빈 문자열이면 필터를 쓰지 않는다.
  - LIKE 특수문자(`%`·`_`)와 이스케이프 문자(`\`)는 글자 그대로 찾는다.
  - NUL 문자(`\u0000`)가 있으면 400 `INVALID_INPUT`이다. PostgreSQL 문자열이 0x00을 담을 수 없어 그대로 넘기면 500이 난다.
- 잘못된 파라미터: 정수가 아닌 `categoryId`, NUL이 있는 `keyword`, 해석할 수 없는 `cursor`, 1~100 정수가 아닌 `size`는 400 `INVALID_INPUT`이다. 틀린 항목을 모두 모아 `details.fields`(`field`, `reason`)에 담는다.
  - ROC-125에서 대체: 앞뒤 공백을 지운 뒤 50자(코드 포인트)를 넘는 `keyword`도 400 `INVALID_INPUT`이다(NUL이 있으면 NUL 오류만). [2026-11-02-shopping-search.md](2026-11-02-shopping-search.md)
- 구현: #49가 만드는 `product.Product` 엔티티와 충돌하지 않게 엔티티를 쓰지 않는다. `shopping` 패키지에서 `NamedParameterJdbcTemplate` 조회 전용 SQL로 필요한 컬럼만 읽는다.
- 역할: `SecurityConfig`는 바꾸지 않는다. 소비자·운영자 허용과 기업 거부는 #46(ROC-110)의 경로 규칙(`/products/**`)이 맡는다. 지금은 인증만 확인한다(비회원 401).
- 오류 메시지 문구는 명세에 없어 구현 담당이 정했다.
  - `PRODUCT_NOT_FOUND`: "상품을 찾을 수 없습니다."
  - `details.fields[].reason`: "categoryId는 정수로 입력해 주세요.", "검색어에 사용할 수 없는 문자가 있습니다.", "커서 값이 올바르지 않습니다.", "size는 1~100 사이 정수로 입력해 주세요."
    - ROC-125에서 대체: "검색어는 50자 이하로 입력해 주세요."가 추가됐다. [2026-11-02-shopping-search.md](2026-11-02-shopping-search.md)

## 고려한 대안
- `product.Product` 엔티티를 이 API에서 만들거나 넓혀 쓰기(ROC-114 ADR의 안내): #49가 같은 이름으로 만들어 병합할 때 충돌한다. 조회 전용 SQL로 구현했다.
- `categoryId`에 하위 카테고리 포함: 명세에 근거가 없고, 상품은 세부 카테고리에만 달려 정확 일치로 충분하다.
  - ROC-125에서 대체: 장보기 카테고리 버튼이 중분류(명세 §5)라 하위 카테고리를 포함하기로 바꿨다. [2026-11-02-shopping-search.md](2026-11-02-shopping-search.md)
- 진열 범위에 `category.isOpen`·기업 정지 반영: 정해진 규칙이 없어 `status = 'listed'`만 봤다.
- 키워드를 원소 전체 일치로 찾아 GIN(keywords) 인덱스 사용: 부분 일치가 검색 화면에 맞아 부분 일치를 골랐다. 대신 인덱스를 쓰지 못한다.
- NUL이 있는 keyword를 지우고 검색: 입력을 조용히 바꾸지 않고 다른 파라미터 오류와 같은 400으로 알린다.
- 형식이 틀린 `productId`를 404 `PRODUCT_NOT_FOUND`로 응답: 다른 API(ROC-113)의 경로 UUID 처리와 같게 400을 유지했다.
- 공통 커서 클래스로 뽑아 ROC-113과 함께 쓰기: #47과 같은 경로·이름이 되어 충돌한다. 공통 규칙(ROC-14)이 정해질 때 합친다.

## 영향
- 바뀌는 것: backend `shopping` 패키지(새로 추가: 컨트롤러·서비스·조회 SQL·커서·응답 레코드), `ErrorCode`(`PRODUCT_NOT_FOUND` 추가), README(주소 표·구조). 마이그레이션은 바꾸지 않았다.
- frontend: 목록은 `nextCursor`를 그대로 다음 요청의 `cursor`로 보낸다. `imageUrl`은 대표 이미지의 공개 주소다(ROC-121 병합 전에는 `null`이었다). 400 `INVALID_INPUT`은 `details.fields[].field`로 어느 파라미터가 틀렸는지 알 수 있다.
- 수정해야 할 문서: Confluence 백엔드 API 명세서 §8(커서 형식, 기본·최대 size, 정렬, categoryId·keyword 규칙, 400 `details.fields`, `PRODUCT_NOT_FOUND` 메시지, 형식이 틀린 productId 400)
  - ROC-125에서 대체: categoryId(하위 카테고리 포함)·keyword(상품명·keywords 검색, 50자 상한) 규칙은 이 ADR이 아니라 새 ADR과 `2026-10-29-confluence-spec-gaps.md` §8 ROC-125 행을 기준으로 옮긴다. [2026-11-02-shopping-search.md](2026-11-02-shopping-search.md)
- 후속 작업
  - (완료) #46(ROC-110) 병합 뒤: 기업 토큰 403 테스트 추가. 목록·상세 모두 403 `FORBIDDEN`
  - (완료) #48(ROC-121) 병합 뒤: `imageUrl` 생성
  - #49(ROC-114) 병합 뒤: `product.Product` 엔티티로 바꿀지 결정
  - ROC-14: 공통 페이지네이션 규칙이 정해지면 커서 클래스를 통합

## 확인 필요
- 성능: keyset 정렬(`listedAt desc, id desc`)에 맞는 인덱스가 없다(지금 인덱스는 `(categoryId, status)`·GIN(keywords)). 키워드 부분 일치(ILIKE + unnest)도 GIN 인덱스를 쓰지 못한다. 상품 수가 늘면 `(status, listedAt, id)` 인덱스나 pg_trgm 등을 검토한다.
- 공통 페이지네이션 규칙(ROC-14)이 확정되면 이 목록과 ROC-113 목록의 커서 클래스를 하나로 합친다.
- #49 병합 뒤 조회 전용 SQL을 `product.Product` 엔티티로 바꿀지는 정하지 않았다.
- keyword 길이 상한은 정하지 않았다. → ROC-125에서 대체: 50자. [2026-11-02-shopping-search.md](2026-11-02-shopping-search.md)
- Confluence API 명세서 §8에 이 ADR 내용을 반영해야 한다.
