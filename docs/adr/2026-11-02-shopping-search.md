# 장보기 상품 검색: categoryId 하위 카테고리 포함, keyword 상품명·keywords 검색, keyword 50자 상한

- 상태: 일부 대체됨(keyword 규칙은 [2026-11-11-shopping-search-synonyms-typo.md](2026-11-11-shopping-search-synonyms-typo.md)가 대체: 띄어쓰기·대소문자 무시, 동의어, 카테고리 이름 일치, 오타 교정. `categoryId` 하위 포함·keyword 50자 상한·NUL·AND는 그대로)
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-125(선행 ROC-111, 프론트 ROC-36), 에픽 05-05, Confluence 백엔드 API 명세서 §5·§8·§14 · FR-024 · 공통 ADR-010 · 공통 ADR-023(제안) · ADR-032, `2026-10-29-shopping-product-api.md`(이 ADR이 categoryId·keyword 규칙을 대체), `2026-10-29-confluence-spec-gaps.md`

## 배경
FR-024(Must)는 "소비자는 카테고리와 키워드로 상품을 검색한다. | 조건에 맞는 상품만 표시된다."이다.
API 명세서 §8 [초안]은 `GET /products`의 조회 조건을 `categoryId`·`keyword`·`cursor`·`size`로, 노출 범위를 `status = listed`로, 키워드 검색 대상을 `product.keywords`로 정했다.
명세 §5에서 장보기 카테고리 버튼(라면·과자·음료 …)은 `GET /categories`의 중분류(depth 2)이고, 스키마상 `product.categoryId`는 세부 카테고리(depth 3)다.

ROC-111 구현(`2026-10-29-shopping-product-api.md`)은 `categoryId`를 정확히 같은 값만 찾았다. 이대로면 중분류 버튼을 눌러도 세부 카테고리에 달린 상품이 하나도 나오지 않는다.
keyword는 `keywords` 원소만 찾아, 상품명에 있는 낱말로 검색해도 keywords에 없으면 나오지 않았다. keyword 길이 상한도 정하지 않았다.

## 결정
- `categoryId`는 그 카테고리와 그 아래 모든 하위 카테고리의 상품을 돌려준다.
  - 대분류(depth 1)·중분류(depth 2)를 주면 그 아래 모든 세부 카테고리 상품이 나온다.
  - 세부 카테고리(depth 3)를 주면 지금과 같이 그 카테고리 상품만 나온다.
  - 형식(int 범위 정수)이 맞지만 없는 카테고리는 지금처럼 빈 목록이다.
  - 구현은 재귀 CTE다. `category.parentCategoryId`를 따라 내려가며 하위 카테고리 id를 모으고(`with recursive … union`), `product.categoryId`가 그 안에 있으면 고른다.
- `keyword`는 상품명(`product.name`) 또는 `keywords` 원소 중 하나라도 검색어를 포함하면(부분 일치) 돌려준다.
  - 둘 다 일치해도 상품은 한 번만 나온다(상품 행에 거는 조건이라 행이 늘지 않는다).
  - 나머지는 기존 규칙 그대로다: 대소문자 무시(ILIKE), 앞뒤 공백 제거, 빈 값이면 필터 없음, `%`·`_`·`\`는 글자 그대로, NUL이 있으면 400.
  - ROC-284(2026-11-11): 위 일치 규칙은 [2026-11-11-shopping-search-synonyms-typo.md](2026-11-11-shopping-search-synonyms-typo.md)로 바뀌었다. 상품명·`keywords`를 띄어쓰기·대소문자 무시로 비교하고, 동의어와 카테고리 이름도 찾고, 결과가 없을 때만 오타를 고친다. ILIKE가 아니라 소문자·공백 제거 값의 `like any`로 비교한다. 아래 나머지 규칙(앞뒤 공백 제거, 빈 값, `%`·`_`·`\`, NUL)은 그대로다.
- `keyword` 길이 상한은 50자다.
  - 앞뒤 공백을 지운 뒤 코드 포인트로 센다. 50자는 통과, 51자부터 400 `INVALID_INPUT`이다.
  - 다른 파라미터 오류와 함께 `details.fields`에 모은다. `reason`은 "검색어는 50자 이하로 입력해 주세요."다.
  - NUL이 있으면 NUL 오류 하나만 담는다. 한 파라미터에 항목을 하나만 두는 기존 방식(`field`당 1개)을 따랐다.
- `categoryId`와 `keyword`를 함께 주면 두 조건을 모두 만족하는 상품만 나온다(AND).
- 그 밖의 규칙(노출은 `status = 'listed'`만, `isOpen`·기업 정지 미반영, 정렬 `listedAt desc, id desc`, base64url 커서, `size` 기본 20·최대 100, 오류 형식)은 ROC-111 그대로다.

## 고려한 대안
- depth가 3단계라는 점을 이용한 조인(세부 카테고리 → 부모 → 조부모를 붙여 셋 중 하나가 `categoryId`인 상품): SQL은 단순하지만 스키마가 3단계 구조를 강제하지 않는다.
  - `depth` CHECK는 1~3과 "depth 1이면 부모 없음"만 본다. 부모의 depth가 자식보다 1 작은지, 상품이 세부 카테고리에만 달리는지는 확인하지 않는다(운영자가 적재하는 기존 상품은 등록 건 API의 세부 카테고리 검사를 거치지 않는다).
  - ADR-023(소분류 추가)·ADR-032(카테고리 데이터 마이그레이션)로 트리 모양이 바뀌면 조인을 고쳐야 하고, 고치지 않으면 상품이 조용히 빠진다.
  - 재귀 CTE는 깊이와 상관없이 같은 결과를 내고, `union`이 이미 모은 id를 버려 잘못된 순환 데이터가 있어도 끝난다.
  - 카테고리 표는 수백 행 수준이고 `unique ("parentCategoryId", name)` 인덱스로 자식을 찾으므로 비용 차이는 작다.
- 카테고리 id 목록을 애플리케이션에서 먼저 읽어 `in (…)`으로 넘기기: 쿼리가 두 번이 되고, 같은 일을 DB 한 번으로 할 수 있어 고르지 않았다.
- keyword를 명세대로 `keywords`만 검색: keywords를 비워 둔 기존 상품은 이름으로도 찾을 수 없다. 사용자가 상품명까지 넓히기로 정했다(명세보다 넓어지는 결정이라 spec-gaps에 기록).
- 50자 초과 검색어를 잘라서 검색: 입력을 조용히 바꾸지 않고 NUL과 같이 400으로 알린다.
- 길이를 UTF-16 길이(`String.length()`)나 바이트로 세기: 이모지 등이 2자 이상으로 세어져 화면 글자 수와 달라진다. 반려 사유 500자(ROC-130)처럼 코드 포인트로 센다.

## 영향
- 바뀌는 것: `shopping/persistence/ShoppingProductQuery`(카테고리 재귀 CTE, 상품명 ILIKE 추가), `shopping/service/ShoppingProductService`(keyword 50자 검사), `ShoppingProductApiTests`. 마이그레이션·응답 필드는 바꾸지 않았다.
- frontend(ROC-36): 중분류 버튼의 `categoryId`를 그대로 보내면 그 아래 세부 카테고리 상품이 모두 나온다. 검색창은 50자를 넘기지 않게 막고, 400 `INVALID_INPUT`의 `details.fields[].field = keyword`로 안내할 수 있다. 빈 결과(`items: []`)는 명세 §8대로 "조건에 맞는 상품이 없습니다."와 카테고리 바로가기를 보여 준다.
- 수정해야 할 문서: Confluence 백엔드 API 명세서 §8(categoryId 하위 포함, keyword 검색 대상에 상품명 추가, keyword 50자 상한) — `2026-10-29-confluence-spec-gaps.md` §8 ROC-125 행
- 후속 작업: 아래 확인 필요

## 확인 필요
- 공통 ADR-023 [제안]의 상위 카테고리 보정 범위: "상품이 봉지라면·컵라면처럼 올린 소분류로 분류되면, 키워드 조회 때 원래 상위 카테고리(라면)로도 함께 조회한다." 이 ADR의 하위 포함 조회로는 이 보정이 처리되지 않는다. ADR-023은 4단계(봉지라면·컵라면)를 소분류로 올리면서 "라면" 노드를 없애므로, "라면" categoryId로 그 아래를 모아 줄 상위 노드가 없다. 하위 포함 조회가 처리하는 것은 중분류 버튼으로 그 아래 소분류 상품을 모두 보는 경우뿐이다. 카테고리 시드(ROC-155·170)가 들어온 뒤 "라면"을 어느 depth로 두는지 보고 다시 정한다. 키워드 검색에서 카테고리 이름(예: "라면")으로도 그 카테고리 상품을 찾아야 하는지는 정하지 않았고 구현하지 않았다. → 해결됨(2026-11-11, ROC-284): 검색어가 2자 이상이면 세부 카테고리(depth 3)의 이름 낱말이 검색어(나 동의어 변형)와 같거나 검색어로 끝나는 카테고리의 상품도 찾는다(기타·식품 같은 일반어만으로는 제외). "라면"은 봉지라면·컵라면 상품을 찾는다([2026-11-11-shopping-search-synonyms-typo.md](2026-11-11-shopping-search-synonyms-typo.md) 3).
- ADR-032 카테고리 데이터 마이그레이션 이후 재확인: 실제 카테고리 트리가 들어오면 대분류·중분류 조회 결과와 응답 시간을 다시 본다.
- 검색 인덱스 성능: 상품명·keywords 부분 일치(ILIKE + unnest)는 지금 인덱스(B-tree `(categoryId, status)`, GIN(keywords))를 쓰지 못한다. 상품 수가 늘면 pg_trgm GIN 인덱스(`name`, keywords 문자열화)를 마이그레이션으로 검토한다.
- 장보기 정렬(명세 §14): 지금은 `listedAt desc, id desc` 하나다. 검색 결과 정렬(정확도·인기순 등)은 명세 §14 결정 뒤에 정한다.
