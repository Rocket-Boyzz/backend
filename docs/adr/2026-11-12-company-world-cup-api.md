# 기업 월드컵 API: 후보 조회 type 필수, 등록 201·멱등 재생, 후보 규칙 오류 코드 세분, 정지 기업은 조회·등록만 403(내리기는 허용), 내리기는 조건부 UPDATE

- 상태: 확정 (저장소 결정. 근거인 공통 ADR-070은 아직 제안)
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-287(이 작업, 선행 ROC-286), ROC-312(후보 조회 categoryId 필터, 아래 8절), `2026-11-02-shopping-search.md`(categoryId 규칙 원본), ROC-288(소비자 월드컵 API), ROC-299(상품이 내려가면 그 상품이 든 월드컵 처리), 공통 ADR-070(2026-11-12, 제안), `2026-11-12-world-cup-schema.md`("서비스·후속 작업이 지킬 점"), `2026-11-04-company-product-list.md`(커서·정지 기업 선례), `2026-11-02-virtual-order-idempotency.md`(멱등 순서 선례), `2026-10-29-product-review-submit-approve.md`, `2026-11-02-shopping-search.md`·`2026-11-11-shopping-search-synonyms-typo.md`(검색 정규화), `2026-10-29-confluence-spec-gaps.md`

## 배경
기업이 자사 테스트 상품과 기존 상품 8개로 월드컵을 열고, 목록을 보고, 내릴 수 있어야 한다. 공통 ADR-070(제안)과 Jira ROC-287 본문은 경로·필드·검증 규칙을 정했지만 아래는 정하지 않았다: `type`을 생략했을 때, 응답 상태 코드, 검증 순서, 후보 규칙 위반의 오류 코드 모양, 정지 기업, 멱등 종류, 내리기의 동시성. 저장소 선례(자사 상품 목록·진열 요청·가상 주문·상품 내리기)를 따라 정했다.

## 결정

### 엔드포인트 (모두 `/api/v1` 아래, 기업 전용)
| 요청 | 성공 응답 |
|---|---|
| `GET /company/world-cup-candidates?type=upcoming\|existing&categoryId&keyword&cursor&size` | 200 `{ items: [{ id, name, price, unitLabel, imageUrl, productType, categoryId }], nextCursor }` |
| `POST /company/world-cups` + `Idempotency-Key` + `{ title, description?, productIds }` | 201 `{ id, title, description, status, createdAt, closedAt, completedCount }` |
| `GET /company/world-cups?cursor&size` | 200 `{ items: [위와 같은 항목], nextCursor }` |
| `POST /company/world-cups/{worldCupId}/close` | 200 위와 같은 항목 |

경로 규칙 `/company/**`가 이미 기업이 아닌 계정을 403 `FORBIDDEN`, 토큰이 없으면 401 `UNAUTHORIZED`로 막는다(`RoleAccessRules`, 바꾸지 않았다). 기업은 토큰으로만 정하고 경로·쿼리·본문에 기업 ID를 받지 않는다. 숫자·ID 파라미터는 문자열로 받아 형식 오류를 기업 상태(403) 뒤에 알린다.

### 1. 후보 조회
- **`type`은 필수**다. 없거나 `upcoming`·`existing`이 아니면(대소문자 구분) 400 `INVALID_INPUT`(`details.fields`에 `type`). 생략을 "둘 다"로 두면 자사 테스트 상품 수십 건과 기존 상품 수천 건이 한 커서에 섞여 한 페이지가 대부분 기존 상품이 되고, 어느 쪽을 읽고 있는지 화면이 알 수 없다. 기존 선례: 자사 상품 목록은 `status` 필터를 만들지 않아 비교할 선례가 없고, 장보기의 `categoryId`·`keyword`는 생략이 "전체"지만 그것은 한 종류의 목록이다. 후보 조회는 두 종류가 성격이 달라 탭 둘로 나뉜 화면(ADR-070)과 맞게 하나씩만 준다.
- `upcoming`: 토큰의 기업의 `productType='upcoming'`·`status='listed'` 상품만. 다른 기업의 테스트 상품과 내린 상품은 나오지 않는다. `existing`: `productType='existing'`·`status='listed'`(회사 제한 없음, 카테고리는 `categoryId`로 고른다: 8절).
- `keyword`: 상품명 부분 일치이고 대소문자·띄어쓰기를 무시한다. 장보기 검색(ROC-284)의 정규화 규칙(`SearchText.normalize`, 소문자·공백 문자 제거)을 재사용해 SQL에서 상품명을 같은 모양으로 바꿔 `like`로 비교한다. 동의어·오타 교정·카테고리 이름·`keywords` 일치는 쓰지 않는다(기업이 이름을 알고 고르는 화면이고, 장보기의 "0건이면 교정" 규칙은 두 번 쿼리해 커서와 얽힌다). 앞뒤 공백을 지우고, 정규화하면 빈 문자열(NBSP 등)이면 검색어가 없는 것과 같다. 50자(코드 포인트)를 넘거나 NUL 문자가 있으면 400 `INVALID_INPUT`(장보기 검색과 같다). `%`·`_`·`\`는 글자 그대로 찾는다.
- 항목 필드 일곱 개: `id`, `name`, `price`(원 정수), `unitLabel`, `imageUrl`(대표 이미지 공개 주소 = `rocket.storage.public-base-url` + "/" + storageKey), `productType`, `categoryId`(ROC-312에서 추가, 8절). 회사명·소유 기업 ID는 싣지 않는다.
- 정렬·커서·size: `listedAt` 내림차순, 같으면 `id` 내림차순, base64url keyset 커서(`ShoppingProductCursor` 재사용), `size` 기본 20(1~100), 마지막 페이지의 `nextCursor`는 `null`(ADR-047 선례, 자사 상품 목록과 같다). 틀린 `type`·`categoryId`·`keyword`·`cursor`·`size`는 모두 모아 `details.fields`로 알린다. 확인 순서는 자사 상품 목록과 같다: 기업 아님 403 → 계정 없음 401 → 정지 403 → 입력 400.

### 2. 등록
- 만들자마자 `status='open'`, `companyId`는 토큰의 기업. `closedAt`은 없다. (V13~V14는 주최자 종류 컬럼에 `company`도 넣었으나 V15가 그 컬럼을 없앴다. [2026-11-12-world-cup-company-only.md](2026-11-12-world-cup-company-only.md))
- **응답은 201**이다(기존 생성 API인 등록 건 생성·수정본 저장·진열 요청·가상 주문이 모두 201). 본문은 목록 항목과 같은 7필드이고 `description`은 없으면 `null`(키 유지), `completedCount`는 0이다.
- **검증 순서**: 역할(경로 규칙) → 기업 계정 없음 401 → 정지 403 → `Idempotency-Key` 헤더 400 → 같은 키 재생·다른 요청 409 → 형식 400 `INVALID_INPUT` → 개수 400 `WORLD_CUP_CANDIDATE_COUNT` → 후보 규칙 400 `INVALID_WORLD_CUP_CANDIDATE`. 가상 주문과 같이 형식·개수·후보 검사를 `IdempotencyService.execute` 안에서 한다. 그래서 (a) 같은 키 재요청은 그 사이 후보 상품이 내려가도 처음 응답을 재생하고, (b) 업무 오류로 실패하면 멱등 기록도 롤백되어 같은 키로 고친 본문을 다시 보낼 수 있다.
- **형식 검사**(틀린 항목을 모두 `details.fields`에, 항목 이름은 `title`·`description`·`productIds`·`productIds[i]`):
  - `title`: 문자열이어야 한다. 앞뒤 공백을 지운 뒤 비어 있거나(NBSP·전각 공백뿐인 것도 빈 값) 30자(코드 포인트)를 넘거나 NUL이 있으면 오류.
  - `description`: 없음·`null`·문자열만. 앞뒤 공백을 지운 뒤 비면 `null`로 저장, 40자(코드 포인트)를 넘거나 NUL이 있으면 오류.
  - `productIds`: 배열이고 원소가 모두 uuid 8-4-4-4-12 형식 문자열이어야 한다(대소문자 무관). 틀린 원소는 최대 10개까지만 알린다.
  - 본문이 없거나 JSON 객체가 아니면 `title`·`productIds`가 빠진 것으로 본다. JSON이 아니면 공통 400 `INVALID_INPUT`(필드 없음).
  - 길이는 DB CHECK와 같은 코드 포인트 수로 센다(스키마 ADR (e)).
- **개수**: 원소 수가 8이 아니면(distinct가 아님) 400 `WORLD_CUP_CANDIDATE_COUNT`, `details`는 `{ required: 8, actual: n }`. 상품이 있는지는 보지 않는다. 형식 오류가 하나라도 있으면 개수보다 형식 오류가 먼저다.
- **후보 규칙**(모두 400 `INVALID_WORLD_CUP_CANDIDATE`, `details.reason`으로 구분, 앞의 것이 먼저):
  1. `DUPLICATE_PRODUCT`: 같은 상품이 두 번 이상(대소문자만 다른 uuid도 같은 상품). `details.productIds`는 겹친 상품.
  2. `PRODUCT_NOT_AVAILABLE`: 없는 상품, 진열 중(`listed`)이 아닌 상품, 다른 기업의 테스트 상품. **셋을 구분하지 않는다**(다른 기업의 상품이 있는지·누구 것인지 드러내지 않는다, 가상 주문의 `PRODUCT_NOT_LISTED`와 같은 방식). `details.productIds`는 그 상품들을 요청 순서대로.
  3. `NO_OWN_TEST_PRODUCT`: 자사 테스트 상품이 하나도 없다.
  - 코드를 `WORLD_CUP_CANDIDATE_COUNT`와 따로 둔 것은 Jira 본문이 정한 대로다. `reason`·`productIds`는 ADR-070에 없는 추가 필드이고, 화면이 문제 카드를 짚고 상황별 안내를 쓸 수 있게 했다. 메시지는 한 문장으로 세 경우를 모두 설명한다.
- **저장**: 월드컵 1행과 후보 8행을 한 트랜잭션에서 저장한다. 중복이 없음을 확인한 뒤 저장하므로 `saveAll`이 같은 키를 병합해 1행으로 줄이는 일(스키마 ADR (d))이 없다. 후보 상품이 검사와 저장 사이에 내려가는 경합은 ROC-299가 막는다: 후보 상품 행을 `FOR SHARE`로 id 순으로 읽어, 내리는 요청과 서로 기다리게 한다(`2026-11-12-world-cup-auto-close.md`).

### 3. 멱등 종류와 요청 해시
- `IdempotentRequestType.WORLD_CUP_CREATE`(`world_cup_create`)를 더하고 **V14**(`V14__idempotency_world_cup_create.sql`)가 `idempotencyRecord_requestType_check`를 새 값 목록으로 바꾼다(V2는 고치지 않았다). `resourceId`는 `worldCup.id`.
- 헤더 누락·공백뿐·255자 초과는 400 `INVALID_INPUT`(fields `Idempotency-Key`), 같은 키로 다른 요청은 409 `CONFLICT`. 진열 요청·가상 주문과 같다.
- **요청 해시는 서버가 같게 보는 요청을 같게 본다**: 제목·설명은 앞뒤 공백을 지우고(설명은 없음·`null`·공백뿐이 같다), `productIds`는 순서를 무시하고 uuid를 소문자로 바꿔 정렬한 목록으로 쓴다. 후보의 순서는 저장하지 않으므로(ADR-070) 순서만 다른 요청은 결과가 같은 요청이다. 필드 순서와 모르는 필드는 해시에 들어가지 않는다. 가상 주문의 해시처럼 JSON 한 줄로 만들어 줄바꿈이 든 값이 다른 필드와 섞이지 않게 한다.
- **재생 응답은 처음 응답과 같게 만든다**: 그 사이 월드컵이 닫히거나 결과가 쌓여도 `status: open`·`closedAt: null`·`completedCount: 0`으로 응답한다(`CompanyWorldCupItem.asJustCreated`). 새로 만든 응답도 같은 경로로 만든다.

### 4. 내 월드컵 목록
- 토큰의 기업의 월드컵만(진행 중·닫힘 모두). 다른 기업의 월드컵은 나오지 않는다.
- 정렬 `createdAt` 내림차순, 같으면 `id` 내림차순(V13 인덱스 `worldCup_companyId_createdAt_id_idx`), 커서·`size`는 후보 조회와 같다. 커서의 시각 자리(`ShoppingProductCursor.listedAt`)에 `createdAt`을 넣는다. 커서 형식은 불투명 문자열이라 바깥에서 보이지 않고, 키 이름만 다르다. 공통 페이지네이션 규칙은 ROC-14.
- `completedCount`는 그 월드컵의 `worldCupResult` 행 수다. 같은 소비자가 같은 월드컵을 여러 번 마친 것도 각각 센다(스키마가 소비자·월드컵 UNIQUE를 두지 않는다). 목록을 읽는 SQL 한 번에 상관 서브쿼리로 함께 센다.
- 틀린 `cursor`·`size`는 모두 모아 400 `INVALID_INPUT`. 확인 순서는 후보 조회와 같다.

### 5. 내리기
- 요청 본문 없음. 확인 순서: 역할(정지 기업은 확인하지 않음, 아래 6절) → `worldCupId` 형식 400 `INVALID_INPUT`(fields `worldCupId`) → 없는 월드컵 404 `WORLD_CUP_NOT_FOUND`(새 코드, 소비자 월드컵 API와 공유) → 다른 기업의 월드컵 403 `FORBIDDEN_COMPANY`(응답에 월드컵 내용을 싣지 않는다).
- 진행 중이면 `status='closed'`와 `closedAt=now()`(DB 시각, 만든 시각 `createdAt`과 같은 시계)를 **함께** 바꾼다(스키마 ADR (a), CHECK `worldCup_closedAt_check`). 이미 닫혀 있으면 아무것도 바꾸지 않고 200과 현재 상태를 돌려준다(상품 내리기와 같은 멱등). 닫은 시각은 처음 값 그대로다.
- **동시성**: 조건부 `update … where id = ? and status = 'open'`이다. 같은 월드컵을 동시에 내리면 뒤의 요청은 앞의 요청이 커밋한 뒤 조건을 다시 보고 0건을 바꿔서 `closedAt`이 덮어써지지 않는다. 읽기 → 쓰기 사이의 행 잠금을 쓰지 않는다. 응답은 update 뒤에 현재 행을 읽어 만들므로 모든 요청이 같은 닫은 시각을 받는다.
- 후보·우승 결과 행은 건드리지 않는다. 다시 여는 경로는 없다.

### 6. 정지 기업
- **후보 조회·등록·내 월드컵 목록**은 정지 기업(`company.status='suspended'`)이 남은 accessToken으로 부르면 403 `ACCOUNT_SUSPENDED`다. 정지 확인은 입력 검증과 헤더 검사보다 먼저다(자사 상품 목록 선례). 공통 처리는 `ActiveCompanyGuard`.
- **내리기는 정지 기업도 할 수 있다.** 상품 내리기(`CompanyProductService.hide`)처럼 기업 상태를 보지 않고 소유(`Ownership.requireCompany`·`requireOwnedBy`)만 확인한다. 월드컵을 닫는 것은 노출을 줄이는 멱등 동작이라 막으면 정지 기업의 월드컵이 소비자 화면에 계속 열려 있게 된다. 정지 기업도 남의 월드컵·없는 월드컵은 여전히 403 `FORBIDDEN_COMPANY`·404 `WORLD_CUP_NOT_FOUND`다. 이 때문에 내리기는 토큰의 기업 계정이 DB에 있는지도 보지 않는다(없는 계정의 토큰은 어떤 월드컵의 소유자도 아니라 403 `FORBIDDEN_COMPANY`).
- 근거(등록): 정지 기업이 새 월드컵을 소비자 화면에 여는 것은 막아야 한다. 조회 둘은 자사 상품 목록과 같게 막는다.
- JSON 파싱 오류(깨진 본문)는 컨트롤러에 들어가기 전에 처리되므로 정지 기업이어도 400 `INVALID_INPUT`이 먼저다(정지 확인은 서비스에서 한다).

### 7. 새 ErrorCode
| 코드 | 상태 | 메시지(화면에 보인다) |
|---|---|---|
| `WORLD_CUP_NOT_FOUND` | 404 | 월드컵을 찾을 수 없습니다. |
| `WORLD_CUP_CANDIDATE_COUNT` | 400 | 후보를 8개 선택해 주세요. |
| `INVALID_WORLD_CUP_CANDIDATE` | 400 | 후보로 쓸 수 없는 상품이 있습니다. 진열 중인 서로 다른 상품 8개를 고르고 자사 테스트 상품을 1개 이상 넣어 주세요. |

공통 코드 뒤에 두어 `fromStatus`가 같은 상태의 공통 코드를 계속 고른다(`ErrorCodeTests`가 확인).

### 8. 후보 조회 `categoryId` 필터 (ROC-312)
후보가 많아져(기존 상품 약 400개 + 테스트 상품) 기업이 카테고리로 좁혀 고를 수 있어야 한다. 후보 조회에 선택 쿼리 `categoryId`를 더했다.
- **규칙은 장보기 `GET /products`의 `categoryId`와 같다**(`2026-11-02-shopping-search.md`): 그 카테고리와 **모든 하위 카테고리**의 상품이다. 중분류를 주면 아래 세부 카테고리 상품이, 대분류를 주면 아래 모든 상품이 나오고, 상품이 직접 달린 상위 카테고리는 자기 상품도 포함한다. 구현은 장보기와 **같은 SQL 조각**(재귀 CTE, `union`이라 순환 데이터에도 끝남)을 `shopping/persistence/CategorySubtreeCondition`으로 뽑아 두 목록이 함께 쓴다. 규칙이 한쪽만 바뀌어 어긋나지 않게 하려는 것이다.
- `type`(필수)·`keyword`와 **AND**다. `upcoming`이면 자사 진열 중 테스트 상품 중에서, `existing`이면 진열 중 기존 상품 중에서 그 카테고리 상품만 나온다(`type`이 먼저 범위를 정하고 `categoryId`가 좁힌다).
- **값 해석**은 장보기와 같다. 빈 문자열·공백뿐인 값은 생략과 같고(필터 없음), 앞뒤 공백은 지운다. int 범위 10진 정수가 아니면(`abc`, `1.5`, `1e3`, 범위 초과 등) 400 `INVALID_INPUT`이고 `details.fields`에 `categoryId`를 담는다. 다른 파라미터(`type`·`keyword`·`cursor`·`size`) 오류와 **함께 모아** 알리고, 확인 순서는 그대로다(기업 아님 403 → 계정 없음 401 → 정지 403 → 입력 400. 틀린 `categoryId`보다 기업 상태가 먼저다).
- **없는 카테고리 id는 400이 아니라 빈 목록(200 `{ items: [], nextCursor: null }`)이다**(장보기와 같다). 형식이 맞으면 `0`·음수·존재하지 않는 id도 같다.
  - **Jira ROC-312 본문과 다르다.** 본문은 "없는 카테고리 id·형식 오류는 400"이라고 적었지만, 같은 본문이 "규칙은 장보기 `GET /products`의 `categoryId`와 같게"를 우선으로 적었다. 장보기는 형식이 맞고 없는 카테고리면 빈 목록(200)이다(ROC-125 확정 규칙, `ShoppingProductApiTests`가 고정). 한쪽이 400이면 같은 카테고리 id를 두 화면이 다르게 다루게 되므로 **장보기와 같이 빈 목록**으로 정했다. 400은 형식 오류에만 쓴다.
  - 빈 목록으로 해도 frontend에 손해가 없다: 카테고리 id는 `GET /categories`(기업도 부를 수 있다)가 준 값을 그대로 보내므로 없는 id가 나올 일은 카테고리가 바뀐 뒤 낡은 화면이 보낼 때 정도이고, 그때 "해당 카테고리 후보가 없습니다"를 보여 주면 된다. 반대로 400이면 그 화면이 오류 처리 경로를 따로 가져야 한다.
- `categoryId`가 없으면 지금과 같다(하위 호환). 응답 항목에 필드가 하나 늘었을 뿐이다.
- **응답 항목에 `categoryId`(정수)를 더했다.** Jira가 허용한 선택 사항이다. 필터 화면이 후보 카드에 카테고리를 보이거나 선택된 후보가 어느 카테고리인지 알려면 필요하고, 장보기 목록 항목(`ShoppingProductItem`)이 이미 같은 이름으로 싣고 있다. 값은 필터와 달리 하위를 풀지 않은 **상품이 달린 카테고리 자신의 id**(`product.categoryId`)다. 기존 필드는 그대로라 하위 호환이다(모르는 필드를 무시하는 클라이언트는 영향 없음).
- **커서는 그대로다**(`ShoppingProductCursor`, 키는 `listedAt`·`id`). 커서에 필터를 담지 않으므로 **필터(`type`·`categoryId`·`keyword`)를 바꾸면 클라이언트가 `cursor` 없이 처음부터 조회해야 한다.** 필터를 바꾼 채 이전 커서를 보내면 오류가 아니라 그 위치 다음의 새 필터 결과가 나온다(이는 `keyword` 변경 때도 같았다).
- **성능**: 상품 약 400개(실험은 3000개까지)에서 `type=existing&categoryId=` 조합은 계획이 seq scan + 해시 조인이고 실행 시간이 1~3ms다. 플래너가 재귀 CTE 결과를 약 200행으로 어림해서 세부 카테고리 하나(약 70행)여도 `product_categoryId_status_idx`(`(categoryId, status)`)를 고르지 않는다. 장보기 목록도 같은 SQL이라 같은 계획이다. 이 규모에서는 문제가 없어 인덱스·쿼리를 바꾸지 않았다. 수만 건 이상으로 늘어 느려지면 하위 카테고리 id 집합을 먼저 풀어 `in (…)` 목록으로 넘기는 방식을 검토한다.

## 고려한 대안
- **없는 카테고리 id를 400으로**(Jira 본문 문구 그대로): 위 이유로 버렸다. 장보기와 규칙이 갈라진다.
- **`categoryId`를 정확히 같은 카테고리만**: 중분류 버튼을 눌러도 세부 카테고리 상품이 하나도 안 나온다(ROC-125 이전 장보기가 겪은 문제). 하위 포함으로 했다.
- **재귀 CTE 조각을 월드컵 쪽에 복사**: 규칙이 어긋날 위험이 있어 공용 클래스로 뽑았다.
- **응답에 `categoryId`를 넣지 않고 필터만**: 필터는 되지만 화면이 후보의 카테고리를 알 수 없다. 필드 하나 추가는 하위 호환이라 넣었다.
- **`type` 생략을 "둘 다"로**: 위 이유로 버렸다.
- **후보 조회에 동의어·오타 교정 재사용**: 교정은 0건일 때 다른 쿼리를 다시 돌려 커서와 얽힌다(장보기는 `existsListed` 보조 쿼리로 푼다). 기업이 상품 이름으로 고르는 화면에는 과하다. 필요해지면 `ShoppingProductSearch`를 공용으로 올린다.
- **등록 200**: 기존 생성 API가 모두 201이고 새 자원을 만드는 요청이라 201로 맞췄다. 재생도 처음과 같은 201이다(가상 주문·진열 요청과 같다).
- **형식·개수 검사를 `execute` 밖(헤더 직후)에서**: 순수 함수라 결과가 같지만, 같은 키 재요청이 이미 성공한 요청을 다시 검사하게 되고 테스트·문서가 두 갈래가 된다. 가상 주문처럼 안에서 한다. 단 업무 오류로는 기록이 남지 않는다.
- **후보 순서를 해시에 반영**: 후보 순서를 저장하지 않아 순서가 다른 요청의 결과는 같다. 순서만 바꿔 재시도한 요청이 409가 되는 것이 오히려 이상하다.
- **`INVALID_WORLD_CUP_CANDIDATE` 하나에 `reason` 없이**: 중복·내린 상품·자사 0개를 화면이 구분할 수 없다. `reason`을 더했다.
- **다른 기업의 테스트 상품을 별도 이유(`NOT_OWN_PRODUCT`)로**: 그 상품이 있다는 사실과 진열 상태를 알려 주는 정보 노출이다. 없는·내린 상품과 같은 `PRODUCT_NOT_AVAILABLE`로 합쳤다.
- **`closedAt`을 앱 `Clock`으로**: 테스트에서 시계를 멈출 수 있지만 `createdAt`(DB `now()`)과 시계가 달라 닫은 시각이 만든 시각보다 앞설 수 있다. DB 시각을 쓴다.
- **내리기에 `select … for update` 후 상태 확인**: 조건부 update 한 번으로 같은 결과이고 잠금 순서 문제가 없다.
- **JPA 엔티티에 `close()`를 만들어 dirty checking으로 저장**: 동시에 두 요청이 같은 행을 읽고 둘 다 `closedAt`을 쓸 수 있다(마지막 쓴 값이 남는다). 조건부 update가 필요하다.
- **목록 항목마다 `completedCount`를 따로 조회**: N+1이라 상관 서브쿼리로 한 번에 읽는다.

## 영향
- 바뀌는 것: backend `worldcup`(`controller/CompanyWorldCupController`, `service/CompanyWorldCupService`·`CompanyWorldCupCandidateService`·`ActiveCompanyGuard`·`WorldCupCreateRequest`, `persistence/CompanyWorldCupQuery`·`WorldCupProductQuery`, `dto` 4개), `ErrorCode` 3개, `IdempotentRequestType.WORLD_CUP_CREATE`, **V14** 마이그레이션, 테스트(`CompanyWorldCupCandidateApiTests`·`CompanyWorldCupCreateApiTests`·`CompanyWorldCupManageApiTests`·`WorldCupCreateRequestTests`·`IdempotencyWorldCupCreateMigrationTests`·`ErrorCodeTests`), README, `2026-10-29-confluence-spec-gaps.md`.
- 바꾸지 않은 것: V2·V13, 경로 규칙, `ShoppingProductCursor`(재사용만), 기존 기업 API, 월드컵 엔티티·저장소.
- 배포: V14는 CHECK 값을 늘리는 변경이라 옛 인스턴스와 함께 떠 있어도 실패하지 않는다. `idempotencyRecord`는 기록이 적어 CHECK 재검사가 짧다.
- frontend: 후보 선택 화면은 `type`을 항상 보낸다. `nextCursor`가 `null`이 아니면 그대로 다음 `cursor`로 보낸다. 403 `ACCOUNT_SUSPENDED`는 정지 안내로 보낸다. 등록은 `Idempotency-Key`(요청마다 새 uuid, 재시도 때만 같은 값)를 보내고 400 `INVALID_WORLD_CUP_CANDIDATE`의 `details.productIds`로 문제 카드를 짚는다.
- 수정해야 할 문서(다른 사람 문서라 목록만): 백엔드 API 명세서에 월드컵 절(기업 API 4개, 오류 3개) 추가([2026-10-29-confluence-spec-gaps.md](2026-10-29-confluence-spec-gaps.md)에 행을 더했다), 공통 ADR-070에 `type` 필수·`details.reason`·정지 기업·멱등 해시 규칙 반영 여부 확인.
- TC 시나리오 없음: ROC-287 — 기업 월드컵 API(후보 조회·등록·내 월드컵 목록·내리기).
- ROC-312(8절)로 바뀌는 것: `CompanyWorldCupController`·`CompanyWorldCupCandidateService`(쿼리 `categoryId`), `WorldCupProductQuery`·`WorldCupCandidateItem`(`categoryId` 필드), 장보기와 공유하는 `shopping/persistence/CategorySubtreeCondition`(`ShoppingProductQuery`의 재귀 CTE를 옮김, 동작 같음), 테스트 `CompanyWorldCupCandidateApiTests`·`WorldCupApiTestBase`, README, `2026-10-29-confluence-spec-gaps.md`. 스키마·마이그레이션 변경 없음.
- ROC-312 frontend: 필터를 바꾸면 `cursor`를 버리고 처음부터 조회한다. 없는 카테고리·상품이 없는 카테고리는 모두 빈 목록 200이다(400은 형식 오류뿐). 항목의 `categoryId`는 필터 값이 아니라 상품이 달린 카테고리 id다. **Jira 본문의 "없는 카테고리 id는 400"과 다르게 구현했다**(8절).
- TC 시나리오 없음: ROC-312 — 월드컵 후보 카테고리 필터.

## 확인 필요
- 공통 ADR-070은 제안 상태다. 확정되면서 경로·필드·오류 코드가 바뀌면 이 API를 고친다(표·컬럼이 바뀌면 V13·V14를 고치지 않고 새 버전 파일).
- 상품 내리기·월드컵 내리기는 정지 기업을 확인하지 않지만 등록 건·대시보드 등 다른 기업 API와 월드컵 조회·등록은 확인하는 불일치가 남아 있다. 정지 기업의 월드컵을 운영자가 닫는 경로(ROC-298·299)가 생기면 정책을 다시 본다.
- 기업당 월드컵 수 상한과 같은 제목 중복 허용 여부는 정하지 않았다(제한 없음, 같은 제목도 허용).
- 후보 조회의 기존 상품 `type=existing`은 `listedAt`·`id` 정렬에 맞는 인덱스가 없어 진열된 기존 상품 수만큼 정렬한다(장보기 목록과 같은 한계). 수천 건 이상이 되어 느려지면 부분 인덱스를 새 버전 파일로 더한다.
- 후보 상품이 월드컵 등록 뒤 내려가면 그 월드컵은 닫힌다(ROC-299, `2026-11-12-world-cup-auto-close.md`). 월드컵 등록의 후보 상품 `FOR SHARE` 읽기는 멱등 서비스의 "action 안에서 기존 행을 새로 잠그지 않는다" 규칙의 예외다(상품 행을 먼저 잠그고 같은 키를 기다리는 요청이 없다).
- `details.reason` 값(`DUPLICATE_PRODUCT`·`PRODUCT_NOT_AVAILABLE`·`NO_OWN_TEST_PRODUCT`)과 `WORLD_CUP_CANDIDATE_COUNT`의 `details`는 ADR-070에 없는 추가 필드다. 프론트·ADR이 다른 이름을 쓰면 맞춘다.
- `categoryId` 필터(ROC-312): 공통 ADR-070과 Jira 본문의 "없는 카테고리 id는 400"을 장보기 규칙과 맞추려고 빈 목록 200으로 구현했다. 사용자·frontend가 400을 원하면 장보기도 함께 바꿔야 규칙이 같아진다(`CategorySubtreeCondition` 호출 앞에서 `category` 존재 확인을 한 번 하면 된다). 응답 항목의 `categoryId`는 ADR-070에 없는 추가 필드다.
