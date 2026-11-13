# 카테고리 목록: 3단계 전체를 평평한 목록으로, depth → sortOrder → id 순서, isOpen=false 포함

- 상태: 확정. 일부 대체됨(→ 2026-11-03-product-total-amount.md: 항목 필드 7개 → 8개, amountUnit 추가)
- 날짜: 2026-11-03
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-173(프론트 ROC-43, 카테고리 시드 ROC-155·170), Confluence 백엔드 API 명세서 §5 `GET /categories` · 공통 ADR-023(카테고리 3단계) · ADR-032(네이버 코드 NOT NULL·UNIQUE, 제안), `2026-10-29-role-access-rules.md`(#9), `2026-11-02-shopping-search.md`, `2026-10-29-confluence-spec-gaps.md`

## 배경
ROC-173은 `GET /api/v1/categories`로 카테고리 트리를 평평한 목록 `{ items: [{ id, parentCategoryId, depth, name, isOpen, sortOrder, naverCategoryCode }] }`으로 돌려주고, depth 1 대분류·2 중분류·3 소분류(세부 카테고리)를 sortOrder 순서로 주라고 한다.
완료 기준은 "응답에서 3단계 카테고리 전체와 isOpen·naverCategoryCode를 확인할 수 있다", "FE가 depth 2(중분류)·depth 3(소분류) 선택 목록을 만들 수 있다"이다.
명세 §5는 "isOpen이 false면 메뉴에 '준비 중'"이라고 한다. 프론트(ROC-43)는 이 응답 모양으로 목데이터를 만들었다.

`category` 표(V1)에는 `sortOrder smallint default 0`이 있지만, 같은 sortOrder끼리의 순서, depth가 다른 행 사이의 순서는 정해지지 않았다.
`naverCategoryCode`는 아직 NULL을 허용한다(ADR-032의 NOT NULL·UNIQUE는 제안). 역할 규칙은 ROC-110에서 이미 두었다(로그인한 모든 역할, 비회원 401).

## 결정
- 응답은 `{ "items": [...] }` 하나이고 페이지네이션·`nextCursor`가 없다. 카테고리는 49개 수준이라 한 번에 준다.
- 항목 필드는 `id`·`parentCategoryId`·`depth`·`name`·`isOpen`·`sortOrder`·`naverCategoryCode` 일곱 개이고, 이름은 DB 컬럼 그대로다.
  - 대분류의 `parentCategoryId`는 `null`이다.
  - `naverCategoryCode`가 NULL이면 키를 빼지 않고 `null`로 준다.
  - `name`은 저장된 값 그대로다(아래 확인 필요).
- 정렬은 `depth` 오름차순 → `sortOrder` 오름차순 → `id` 오름차순이다.
  - depth가 앞이라 부모가 항상 자식보다 먼저 나온다. 프론트는 `parentCategoryId`로 트리를 만들 때 한 번 훑으면 된다.
  - 같은 부모의 자식만 골라내면 그 순서가 곧 `sortOrder` → `id` 순서다. Jira의 "sortOrder 순서"는 형제 사이의 순서로 본다.
  - `id`는 sortOrder가 같을 때(기본값 0 포함) 순서를 고정하려고 둔다.
- `isOpen = false`인 카테고리도 목록에 넣는다. "준비 중" 표시는 화면이 `isOpen`으로 정한다(명세 §5).
- 권한은 기존 경로 규칙 `RoleAccessRules.CATEGORY_LIST_PATH`(#9)를 그대로 쓴다. 비회원·잘못된 토큰·가입용 토큰은 401 `UNAUTHORIZED`, 소비자·기업·운영자는 200이다. 컨트롤러는 계정 상태를 따로 보지 않는다(장보기 상품 목록과 같다).
- 표가 비어 있으면 200 `{ "items": [] }`이다.
- 구현은 JPA `findAll(Sort)` 한 번이다. 엔티티 `Category`에 `sortOrder`·`naverCategoryCode`를 읽기 전용으로 더했다. 스키마는 바꾸지 않았다.

## 고려한 대안
- 트리(중첩 `children`)로 주기: Jira와 프론트 목데이터가 평평한 목록이고, 프론트가 depth로 선택 목록을 바로 거를 수 있어 고르지 않았다.
- 정렬을 `sortOrder` → `id`만(depth 없이): 부모가 자식보다 뒤에 나올 수 있어, 프론트가 트리를 만들 때 두 번 훑거나 먼저 모아 둬야 한다.
- 트리 순서(대분류 → 그 아래 중분류 → 그 아래 소분류, 깊이 우선): 사람이 읽기는 좋지만 재귀 CTE나 애플리케이션 정렬이 필요하고, 같은 depth의 선택 목록을 거를 때 이점이 없다.
- `isOpen = false` 제외: 명세 §5가 메뉴에 "준비 중"으로 보이라고 해서 화면이 알아야 한다.
- `naverCategoryCode`가 NULL인 행을 빼거나 빈 문자열로 바꾸기: 값을 조용히 바꾸지 않는다. NOT NULL은 ADR-032가 확정되면 마이그레이션으로 정한다.
- 커서 페이지네이션(§3 공통 규칙): 전체가 수십 개라 화면이 한 번에 받아 트리를 만드는 편이 단순하다. 목록 API 공통 규칙의 예외다.

## 영향
- 바뀌는 것: `category/controller/CategoryController`, `category/service/CategoryService`, `category/dto/CategoryListResponse`·`CategoryItem`(새 파일), `category/entity/Category`(필드 두 개 추가), `CategoryListApiTests`(새 파일). 마이그레이션·역할 규칙은 바꾸지 않았다.
- frontend(ROC-43): 응답 필드 이름은 목데이터와 같다. 중분류 선택 목록은 `depth === 2`, 소분류 선택 목록은 `depth === 3 && parentCategoryId === 선택한 중분류 id`로 거르면 sortOrder 순서가 유지된다. `isOpen === false`면 "준비 중"으로 보인다.
- 수정해야 할 문서: Confluence 백엔드 API 명세서 §5(정렬, isOpen=false 포함, 페이지네이션 없음, naverCategoryCode null) — `2026-10-29-confluence-spec-gaps.md` §5 ROC-173 행
- 후속 작업: ~~카테고리 시드 마이그레이션(ROC-155·170)이 들어오면 실제 49개로 응답을 다시 본다.~~ → V12(ROC-228)로 들어왔다(2026-11-06-category-seed).

## 확인 필요
- 화면 표시 이름: 네이버 원명과 표시용 이름 중 무엇을 `name`으로 줄지(ADR-032 미정). 지금은 `name` 그대로 준다. 표시용 이름 컬럼이 생기면 필드를 더할지 정한다.
- ~~`naverCategoryCode` NOT NULL·UNIQUE(ADR-032 제안): 확정되면 마이그레이션과 함께 응답의 `null` 가능성을 없앤다.~~ → 해소(ROC-227): V11에서 NOT NULL·UNIQUE·공백 금지를 걸어 응답의 `naverCategoryCode`는 이제 `null`이 아니다([2026-11-06-category-naver-code-constraint.md](2026-11-06-category-naver-code-constraint.md)).
- 대분류가 둘 이상이 되면 depth 2 전체 목록에서 다른 대분류의 중분류가 sortOrder 기준으로 섞인다. 지금 트리(대분류 식품 하나)에서는 문제가 없고, 대분류별로 나눠 보여야 하면 프론트가 `parentCategoryId`로 거른다.
- ~~`amountUnit`(g·ml) 요청(Jira ROC-159 댓글, 2026-11-02, 이름은 제안)~~ → 해소(ROC-180): V8에서 `category."amountUnit"`(기본 g, 아이스크림만 ml)을 만들고 항목 맨 뒤에 `amountUnit`을 더했다(`2026-11-03-product-total-amount.md`).
