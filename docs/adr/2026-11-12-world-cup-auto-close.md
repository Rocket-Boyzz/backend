# 후보 상품이 내려가면 그 상품이 든 진행 중 월드컵을 같은 트랜잭션에서 자동으로 닫는다

- 상태: 확정 (저장소 결정. 근거인 공통 ADR-070은 아직 제안)
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-299(이 작업), 선행 ROC-286(표)·287(기업 API)·288·289(소비자 API)·290(랭킹), 공통 ADR-070 결정 8·9(2026-11-12, 제안), `2026-11-12-world-cup-schema.md`, `2026-11-12-company-world-cup-api.md`, `2026-11-12-consumer-world-cup-api.md`, `2026-11-12-world-cup-ranking-api.md`, `2026-11-02-product-hide.md`, `2026-10-29-confluence-spec-gaps.md`

## 배경
- 월드컵의 후보는 월드컵을 만들 때 고른 상품 8개로 고정된다. 후보 상품이 내려가면(`product.status = hidden`) 소비자는 장보기에서 볼 수 없는 상품으로 월드컵을 하게 되고, 그 상품이 우승으로 저장될 수도 있다. ROC-286~290은 이 처리를 ROC-299로 미뤘다.
- 공통 ADR-070 결정 8·9와 Jira ROC-299는 "후보 상품이 내려가면 그 상품이 든 월드컵을 자동으로 내린다"고만 정했다. 어디서 부르는지, 어떤 경로가 상품을 내리는지, 다른 요청과 어떤 순서로 잠그는지, 다시 진열하면 어떻게 되는지는 정하지 않았다.

## 결정
1. **구현 위치는 한 곳**: `com.naeilmarket.rocket.worldcup.service.WorldCupAutoClose.closeOpenContaining(productId)`. 상품을 내리는 쪽이 상품 상태를 바꾼 같은 트랜잭션 안에서 **명시적으로** 부른다. `@Transactional(propagation = MANDATORY)`라 트랜잭션 밖에서 부르면 오류이고(`IllegalTransactionStateException`), 내리기가 롤백되면 월드컵 닫기도 함께 롤백된다.
2. **상품을 내리는 경로는 지금 하나**다: 기업의 자사 상품 내리기 `PATCH /company/products/{productId}` `{ "status": "hidden" }`(`CompanyProductService.hide` → `Product.hide`). 이 서비스가 `closeOpenContaining`을 부른다. 코드 전체를 찾은 결과(아래 "경로 조사")는 다른 경로가 없다. 새 경로(운영자 진열 중단, 기업 정지 시 일괄 내림, 배치 등)를 만들면 그 경로도 같은 트랜잭션에서 같은 서비스를 불러야 한다(`CompanyProductService`·`Product.hide`의 주석에 적었다).
3. **닫는 방식**: 후보 행으로 이 상품이 후보인 **진행 중(`open`) 월드컵 전부**를 찾아(주최자 기업·다른 기업·운영자 모두, V13 `worldCupCandidate_productId_idx`) `status = 'closed'`, `closedAt = clock_timestamp()`를 **함께** 바꾼다(`worldCup_closedAt_check`). 닫는 조건은 월드컵 내리기(`CompanyWorldCupQuery.close`)와 같고, 닫은 시각만 다르다: 내리기의 `now()`는 트랜잭션 시작 시각이지만 여기서는 상품 `hiddenAt`(`clock_timestamp()`)과 같은 시계로 잠금을 기다린 뒤의 실제 닫은 시각을 기록해 `closedAt >= hiddenAt`이다. 이미 닫힌 월드컵은 건드리지 않아 `closedAt`이 처음 값 그대로다. 같은 상품이 여러 월드컵의 후보이면 모두 닫는다.
4. **닫는 쿼리**: ① `select w.id … where w.status = 'open' and w.id in (후보 행) order by w.id for no key update of w`로 월드컵 행을 id 오름차순으로 잠그고 ② 잠근 id를 `update … where id in (…) and status = 'open'`으로 닫는다. 한 문장 `UPDATE … where id in (select …)`로 하지 않은 이유는 아래 "잠금 순서".
5. **이미 내린 상품을 다시 내려도 부른다.** 상품 상태는 바뀌지 않지만(`hiddenAt`도 처음 값 그대로) 그 상품이 든 채 열려 있는 월드컵이 남아 있으면 이때 닫힌다. 남아 있는 월드컵이 없으면 쿼리 한 번이 0건으로 끝난다. 요청을 다시 보내면 "내린 상품이 든 열린 월드컵이 없다"는 상태로 수렴한다.
6. **모인 결과는 보관하고 랭킹은 계속 보인다.** 후보 행·우승 결과는 지우지 않는다. 닫힌 월드컵의 랭킹은 소비자·기업 모두 200이다(ROC-290). 내려간 상품의 이름·이미지를 랭킹에서 가리지 않는다(랭킹은 후보 8개를 모두 보여 주고, 월드컵이 닫혀 있어 소비자 목록·대진에는 나오지 않는다).
7. **다시 진열해도 월드컵을 다시 열지 않는다.** 닫힌 월드컵을 다시 여는 동작은 어디에도 없다(`worldCup`은 `open → closed` 한 방향). 지금은 다시 진열하는 API도 없다(`PRODUCT_LISTED` 409). DB에서 직접 `listed`로 되돌려도 월드컵은 닫힌 채다(`WorldCupAutoCloseApiTests.relistingDoesNotReopenWorldCup`).
8. **응답 모양은 바꾸지 않는다.** 상품 내리기 200 `{ id, name, price, status, listedAt, productDraftId }`와 확인 순서·오류 코드는 ROC-131 그대로다. 월드컵을 몇 개 닫았는지는 응답에 싣지 않는다.

### 경로 조사(상품이 `hidden`이 되는 곳)
- `Product.hide(Instant)`(상태·`updatedAt`·`hiddenAt`을 바꾸는 유일한 엔티티 메서드): 호출처는 `CompanyProductService.hide` 하나다.
- `Product.STATUS_HIDDEN`·`'hidden'`을 쓰는 코드: 위 한 곳 말고는 모두 읽기(`status = 'listed'` 조건, 내린 시각 계산).
- SQL로 `product.status`를 바꾸는 곳: 없다. 마이그레이션은 V6이 기존 `hidden` 행의 `hiddenAt`을 채우는 것뿐이다.
- 운영자 반려·진열 중단(`operator` 패키지는 로그인뿐), 기업 정지(`Company`의 정지는 로그인·토큰 갱신·기업 월드컵 API만 막고 상품을 내리지 않는다), `@Scheduled` 배치, 이벤트 리스너(`PasswordHasher`의 기동 이벤트뿐): 상품을 내리지 않는다.
- 기존 상품(`existing`, `companyId` 없음)은 지금 내리는 API가 없다(기업이 내리려 하면 403 `FORBIDDEN_COMPANY`). 그래서 "기존 상품을 공유한 여러 기업·운영자의 월드컵"은 API가 아니라 `WorldCupAutoClose`를 직접 불러 테스트한다.

### 잠금 순서와 교착 가능성
| 요청 | 잠그는 순서 |
|---|---|
| 상품 내리기 | 상품 행(`FOR NO KEY UPDATE`, `findByIdForUpdate`) → 월드컵 행들(id 오름차순, `FOR NO KEY UPDATE`) → 커밋 |
| 우승 결과 저장 | 월드컵 행 1개(`FOR SHARE`, `lockTarget`). 이어서 결과 INSERT의 외래 키 검사가 월드컵·후보·소비자 행에 `KEY SHARE` |
| 월드컵 등록 | (같은 키의 멱등 advisory lock) → 후보 상품 행들(id 오름차순, `FOR SHARE`) → 새 월드컵·후보 행 INSERT |
| 월드컵 내리기(기업) | 월드컵 행 1개(조건부 UPDATE) |

- **월드컵 행을 쥔 채 상품 행을 잠그는 요청이 없다.** 결과 저장은 후보 행에 `KEY SHARE`만 걸고 후보 행은 상품 행을 갱신하지 않는다. 그래서 잠금 순서가 항상 상품 → 월드컵이고 교착 사이클이 생기지 않는다.
- **결과 저장 ↔ 내리기**: `FOR SHARE`와 `FOR NO KEY UPDATE`는 서로 막는다. 저장 중인 월드컵은 내리기가 저장이 끝나기를 기다렸다가 닫고(저장이 먼저 커밋되고 `closedAt`은 기다린 뒤의 실제 시각(`clock_timestamp()`)이라 `receivedAt`이 `closedAt`보다 앞선다), 내리는 중인 월드컵에 들어온 저장은 내리기가 끝나기를 기다린 뒤 닫힌 상태를 읽어 409 `WORLD_CUP_CLOSED`이고 저장되지 않는다. 결과 저장끼리는 공유 잠금이라 기다리지 않는다.
- **두 내리기가 같은 월드컵 여러 개에 걸릴 때**: 상품 A·B를 동시에 내리는 두 요청이 같은 월드컵 W1·W2를 서로 다른 순서로 잡으면 교착이 된다. 월드컵 행을 `order by id`로 잠가 두 요청이 같은 순서로 잡게 했다(단일 UPDATE는 행을 잠그는 순서가 계획에 달려 있다). 잠금이 풀린 뒤에는 `status = 'open'` 조건을 다시 보므로 다른 요청이 먼저 닫은 월드컵은 건너뛴다.
- **등록 ↔ 내리기(경쟁)**: 등록이 후보 상품을 잠금 없이 읽으면 "진열 중"을 읽은 뒤 상품이 내려가고, 내리는 요청은 아직 커밋되지 않은 새 후보를 보지 못해 닫지 못한 채 **내려간 상품이 든 열린 월드컵**이 커밋된다(ROC-287 ADR이 ROC-299로 미룬 경합). 그래서 등록이 후보 상품 행을 `FOR SHARE`로 id 순으로 읽는다(`WorldCupProductQuery.findProducts`). 내리는 요청이 먼저면 등록이 그 커밋을 기다려 내려간 상품을 `PRODUCT_NOT_AVAILABLE`로 거절하고, 등록이 먼저면 내리는 요청이 등록 커밋을 기다린 뒤 새 월드컵도 닫는다. 두 방향을 모두 테스트가 고정한다.
- **멱등 잠금 규칙과의 관계**: 멱등 서비스는 "action 안에서 기존 행을 새로 잠그지 않는다"를 요구한다(업무 행을 먼저 잡고 같은 키의 advisory lock을 기다리는 요청과의 교착 때문). 등록의 후보 상품 `FOR SHARE`는 action 안이지만, 상품 행을 advisory lock 전에 잠그고 같은 키를 기다리는 요청이 없다(상품 행을 잠그는 곳은 상품 내리기뿐이고 그것은 멱등 키를 쓰지 않는다). 그래서 이 규칙의 예외로 둔다.
- 등록의 `FOR SHARE`는 기존 상품(`existing`) 행에도 걸린다. 지금 기존 상품을 갱신하는 경로는 없지만 생기면(예: 운영자 진열 중단) 그 갱신과 월드컵 등록이 같은 상품 행에서 서로 기다린다. 그 경로는 상품 행 → 월드컵 행 순서를 지키고 `WorldCupAutoClose`를 불러야 한다.
- 등록이 `FOR SHARE`를 잡는 동안 같은 상품을 내리는 요청이 기다리는 시간은 등록 트랜잭션 한 번(수 ms)이다. 반대로 내리기가 커밋하기 전에 그 상품으로 등록하는 요청도 그만큼 기다린다.

## 고려한 대안
- **Spring 이벤트(`@TransactionalEventListener(BEFORE_COMMIT)` 등)**: 경로가 하나뿐이라 호출이 눈에 보이는 명시적 호출이 더 단순하다. 이벤트는 누가 듣는지 코드에서 찾기 어렵고 동기 `@EventListener`는 호출 순서(상품 → 월드컵 잠금)를 흐릿하게 한다.
- **DB 트리거(`product.status`가 `hidden`이 되면 월드컵을 닫음)**: 모든 경로(SQL 직접 수정 포함)를 빠짐없이 덮지만, 월드컵 스키마 ADR이 정한 "DB 장치(트리거)는 두지 않는다"와 맞지 않고, SQL로 `hidden`을 만드는 기존 테스트 데이터와 부딪히며, 닫히는 일이 코드에서 안 보인다.
- **상품을 한 번에 UPDATE(`update … where id in (select …)`)**: 잠그는 순서가 실행 계획에 달려 있어 동시에 같은 월드컵 여러 개에 걸리면 교착 가능성이 남는다. 문장 두 개로 나누는 비용은 인덱스로 찾는 SELECT 한 번이다.
- **후보에서 내려간 상품 빼기·월드컵 삭제**: 대진이 8개에서 깨지고 우승 결과(복합 외래 키)를 지워야 한다. 닫기만 한다(공통 ADR-070 결정 8·9).
- **이미 내린 상품은 월드컵을 건드리지 않음**: 내린 상품이 든 열린 월드컵이 한 번 생기면 영영 닫히지 않는다. 호출 비용이 인덱스 조회 한 번이라 항상 부른다.
- **랭킹에서 내려간 상품의 이름·이미지를 가림**: 랭킹이 8개 후보를 모두 보여 주는 규칙(ROC-290)과 응답 모양(회사명·브랜드 없음)을 바꾸고 상품마다 상태를 읽어야 한다. 월드컵이 닫혀 있어 소비자가 새로 대진으로 들어올 수 없으므로 가리지 않는다.

## 영향
- 바뀌는 것: backend `WorldCupAutoClose`(새), `CompanyProductService.hide`(호출 추가, 응답 불변), `WorldCupProductQuery.findProducts`(`order by id for share`), `CompanyWorldCupService`·`Product.hide`·`ConsumerWorldCup*`·`WorldCupResultService`의 주석. 스키마·마이그레이션 변경 없음(V13의 `worldCupCandidate_productId_idx`가 이미 있다).
- 수정해야 할 문서(다른 사람 문서라 목록만): 백엔드 API 명세서 §7 상품 내리기에 "그 상품이 후보인 진행 중 월드컵도 같은 트랜잭션에서 내려간다"([2026-10-29-confluence-spec-gaps.md](2026-10-29-confluence-spec-gaps.md)에 행을 더했다), 공통 ADR-070 결정 8·9에 닫는 시점(같은 트랜잭션)·다른 기업 월드컵 포함·재진열 시 다시 열지 않음·이미 내린 상품 재요청 처리·랭킹 노출 여부 반영 확인.
- 이 ADR로 해결된 이전 "확인 필요": `2026-11-12-consumer-world-cup-api.md`와 README의 "ROC-299 병합 전까지 내려간 상품이 노출된다", `2026-11-12-world-cup-ranking-api.md`의 랭킹 노출 문구.
- TC 시나리오 없음: ROC-299 — 후보 상품 내림 시 월드컵 자동 내림.

## 확인 필요
- 공통 ADR-070은 제안 상태다. 확정되면서 결정 8·9가 바뀌면(예: 다른 기업 월드컵은 닫지 않음, 알림 추가) 이 구현을 고친다.
- **다른 기업·운영자의 월드컵이 그 월드컵의 주인이 모르는 사이 닫힐 수 있다.** 기존 상품이 후보인 월드컵을 여러 기업이 열 수 있는데 기존 상품을 내리는 경로는 지금 없다. 운영자가 기존 상품을 내리는 경로(ROC-298 등)가 생기면 그 경로도 `WorldCupAutoClose`를 불러야 하고, 월드컵 주인에게 알릴지는 따로 정한다(지금은 알림 없음). 자사 테스트 상품은 다른 기업의 월드컵 후보가 될 수 없어 지금 API로는 내린 기업이 월드컵의 주인이다.
- ROC-299가 배포되기 **전에** 이미 열려 있는 월드컵 중 내려간 상품이 든 것이 있으면 이 변경이 닫아 주지 않는다(그 상품을 다시 내리는 요청이 오면 닫힌다). ROC-286~290이 배포되지 않았다면 해당 데이터는 없다. 있다면 한 번 실행할 SQL로 닫는다: `update "worldCup" set status = 'closed', "closedAt" = now() where status = 'open' and id in (select c."worldCupId" from "worldCupCandidate" c join product p on p.id = c."productId" where p.status = 'hidden')`.
- 닫힌 월드컵을 되살리는 방법이 없다. 상품을 다시 진열(경로 없음)하더라도 새 월드컵을 만들어야 한다.
- 랭킹에 내려간 상품의 이름·이미지가 계속 보인다(결정 6). 기업이 내린 이유가 이름·이미지 노출 중단이라면 랭킹에서도 가려야 하므로 정책이 정해지면 랭킹 API를 고친다.
- 동시 내리기의 교착 방지(월드컵 id 순서 잠금)는 한 번 실행으로는 재현하기 어렵다. 테스트(`concurrentHidesOfProductsInSameWorldCupsFinish`)는 같은 월드컵 25개에 걸린 두 상품을 동시에 내려도 끝나는지 확인하는 보호 장치이고, `order by`를 빼도 통과할 수 있다(인덱스 스캔 순서가 같으면 같은 순서로 잡힌다).
