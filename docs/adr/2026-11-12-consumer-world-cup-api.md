# 소비자 월드컵 API: 조회·결과 저장 모두 소비자 전용, 목록에서 주최자 제거, 대진은 요청마다 섞고 내려간 후보도 그대로, 결과는 중복 판정이 월드컵 확인보다 먼저

- 상태: 확정 (저장소 결정. 근거인 공통 ADR-070은 아직 제안)
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-288(소비자 월드컵 조회), ROC-289(우승 결과 저장, ROC-288과 한 브랜치), ROC-323(목록 대표 상품 `coverProducts`, 아래 6), 선행 ROC-286·287, ROC-299(상품이 내려가면 그 상품이 든 월드컵 처리), 공통 ADR-070(2026-11-12, 제안), 공통 ADR-026(이벤트 id 중복 방지), `2026-11-12-world-cup-schema.md`("서비스·후속 작업이 지킬 점" (c)), `2026-11-12-company-world-cup-api.md`, `2026-11-03-event-duplicate-before-product-check.md`, `2026-10-29-shopping-product-api.md`·`2026-11-02-shopping-search.md`(목록·커서), `2026-10-29-role-access-rules.md`, `2026-10-29-confluence-spec-gaps.md`

## 배경
소비자가 진행 중인 월드컵을 고르고, 후보 8개 대진을 받아 우승 상품을 정하면 그 결과를 서버에 남겨 기업 쪽 랭킹으로 돌려준다. 공통 ADR-070(제안)과 Jira ROC-288·289 본문(Jira가 ADR보다 최신)은 경로·필드·주요 오류를 정했지만 아래는 정하지 않았다: 호출 가능한 역할의 범위, 상세에서 섞기의 방법, 내려간 후보, 결과 검사의 순서와 이미 저장된 id인데 월드컵이 닫힌 경우, 형식·후보 오류의 코드 모양. 저장소 선례(행동 이벤트 수집 ADR-026·ADR 2026-11-03, 장보기 목록·상세, 기업 월드컵 API)를 따라 정했다.

## 결정

### 엔드포인트 (모두 `/api/v1` 아래, 소비자 전용)
| 요청 | 성공 응답 |
|---|---|
| `GET /world-cups?cursor&size` | 200 `{ items: [{ id, title, description, roundSize, coverProducts: [{ id, name, imageUrl }] }], nextCursor }`(`coverProducts`는 ROC-323, 아래 6) |
| `GET /world-cups/{worldCupId}` | 200 `{ id, title, description, roundSize, candidates: [{ id, name, price, unitLabel, imageUrl }] }` |
| `POST /world-cups/{worldCupId}/results` + `{ id, winnerProductId, occurredAt }` | 202 `{ saved: [id], duplicates: [] }`(새로 저장) 또는 `{ saved: [], duplicates: [id] }`(같은 id가 이미 있음) |

### 1. 호출할 수 있는 역할
- **세 API 모두 소비자만** 부른다. `RoleAccessRules.CONSUMER_ONLY_PATHS`에 `/world-cups/**`를 더해 기업·운영자 토큰은 어느 메서드든 403 `CONSUMER_ONLY`(가상 주문·행동 이벤트와 같다), 토큰이 없으면 401 `UNAUTHORIZED`다. 기업이 월드컵을 만들고 내리는 `/company/world-cups/**`는 기존 `/company/**` 규칙 그대로다(바뀌지 않았다).
- 장보기 상품 조회(`/products/**`)는 운영자도 진열 상태 확인용으로 부를 수 있지만, 월드컵은 Jira 본문이 소비자 전용으로 정했다. 운영자가 월드컵을 다루는 경로는 이 API가 아니라 운영자 API(ROC-298·299에서 만든다고 기업 월드컵 ADR이 언급)가 맡는다(아래 "확인 필요").
- 소비자가 아닌 토큰은 월드컵 존재 여부와 상관없이 같은 403이라 월드컵 내용(제목·후보 이름)이 응답에 실리지 않는다.
- 소비자 계정 상태(탈퇴·없는 행)는 **결과 저장(POST)에서만** 확인한다(행동 이벤트와 같다: 행이 없으면 401 `UNAUTHORIZED`, 탈퇴했으면 403 `ACCOUNT_WITHDRAWN`, 형식 검사보다 먼저). 조회 두 개는 기록을 남기지 않고 장보기 조회가 소비자 상태를 보지 않으므로 같게 역할만 본다.

### 2. 목록 `GET /world-cups`
- `status = 'open'`인 월드컵만 준다. 닫힌 월드컵은 나오지 않는다. 주최 기업과 상관없이 함께 나온다. 진행 중인 월드컵이 없으면 200 `{ items: [], nextCursor: null }`.
- **항목은 `id`, `title`, `description`, `roundSize` 네 필드이고, ROC-323부터 대표 상품 `coverProducts`가 더해져 다섯 필드**다(아래 6). `roundSize`는 항상 8이다(후보 수와 같은 상수 `ConsumerWorldCupItem.ROUND_SIZE`). **`organizer` 필드는 없다**: 공통 ADR-070은 `organizer`를 두었지만 Jira ROC-288 최신 본문이 뺐다(BR-003: 소비자에게 누가 만든 월드컵인지, 어느 회사 상품인지 알리지 않는다). 기업 ID·주최 종류·상태·시각·완료 수도 싣지 않고, 후보는 `coverProducts` 2개 외에는 싣지 않는다.
- `description`은 없으면 `null`이고 키는 유지한다(기업 월드컵 응답과 같다).
- 정렬 `createdAt` 내림차순, 같으면 `id` 내림차순(V13 인덱스 `worldCup_status_createdAt_id_idx`). 커서는 기업 월드컵 목록과 같은 방식이다: base64url keyset 커서(`ShoppingProductCursor` 재사용, 시각 자리에 `createdAt`), `size` 기본 20(1~100), 마지막 페이지의 `nextCursor`는 `null`(ADR-047 선례). 틀린 `cursor`·`size`는 모두 모아 400 `INVALID_INPUT`(`details.fields`).

### 3. 상세(대진) `GET /world-cups/{worldCupId}`
- 진행 중인 월드컵만 준다. **없는 월드컵과 닫힌 월드컵은 같은 404 `WORLD_CUP_NOT_FOUND`**(구분하지 않는다. 장보기 상세가 없는 상품과 내려간 상품을 같은 `PRODUCT_NOT_FOUND`로 주는 것과 같다). 닫힌 월드컵의 제목·후보는 응답에 싣지 않는다.
- **형식이 틀린 id는 400 `INVALID_INPUT`**이고 `details.fields`에 `worldCupId`를 담는다. 기존 선례 둘을 확인했다: 장보기 상세(`@PathVariable UUID`)는 400 `INVALID_INPUT`(fields 없음), 기업 월드컵 내리기(ROC-287)는 400 `INVALID_INPUT`(fields `worldCupId`)로 둘 다 400이라 상태·코드가 같고, 항목을 알려 주는 기업 월드컵 쪽 모양을 따른다. 자리를 직접 확인해(`UUID.fromString`이 받아 주는 `1-1-1-1-1` 같은 줄인 형식 거부) uuid 8-4-4-4-12만 받는다.
- 후보 필드는 다섯 개: `id`, `name`, `price`(원 정수), `unitLabel`, `imageUrl`(대표 이미지 공개 주소 = `rocket.storage.public-base-url` + "/" + storageKey, 장보기·후보 조회와 같다). **브랜드·회사명·상품 유형(`productType`)·소유 기업 ID·상품 설명·키워드는 싣지 않는다**(BR-003). 소비자는 어느 후보가 테스트 상품인지 알 수 없다.
- **후보 순서는 부를 때마다 서버가 무작위로 섞는다.** 앞의 두 후보가 첫 경기이고, 이후 대진 진행은 클라이언트가 한다(대진 표·라운드 상태는 서버에 없다, ADR-070). 같은 월드컵을 다시 조회하면 순서가 바뀔 수 있으므로 화면은 처음 받은 순서를 한 판 동안 유지해야 한다.
  - 섞기는 `Collections.shuffle(복사본, RandomGenerator)`다(Java 21의 균등 섞기). 저장소가 준 목록(고정 순서 `product.id`)을 복사해 섞으므로 같은 입력에 같은 `RandomGenerator`(시드를 준 `Random`)를 주면 같은 순서가 나온다. 난수원은 `WorldCupConfig`의 `worldCupRandom` 빈(`java.util.Random`, 스레드에 안전)이고, 보안 목적이 아니어서 `SecureRandom`은 쓰지 않는다. 테스트는 시드를 준 `Random`을 서비스 생성자에 직접 넘긴다(`ConsumerWorldCupServiceTests`).
- **후보 상품이 내려가(hidden) 있어도 8개를 그대로 보여 준다.** 내려간 상품을 빼면 대진이 7개 이하가 되어 8강이 깨진다. 상품 상세·장보기 목록에서는 내려간 상품이 나오지 않지만 월드컵 후보는 월드컵을 만들 때 고정한 8개다. 내려간 상품이 든 월드컵을 닫아 소비자에게서 치우는 일은 상품을 내릴 때 ROC-299가 한다(`2026-11-12-world-cup-auto-close.md`). 닫기 전에 이미 열려 있던 월드컵은 가격·이름·사진이 그대로 나온다. 같은 이유로 목록에서도 그런 월드컵을 빼지 않는다.

### 4. 결과 저장 `POST /world-cups/{worldCupId}/results`
- 본문 `{ id, winnerProductId, occurredAt }`. `id`는 브라우저가 만든 결과 uuid이고 같은 id는 한 번만 저장된다(재시도 때 같은 id를 보낸다). 모르는 필드는 읽지 않는다.
- **판정 순서**(앞에서 걸리면 거기서 끝난다):
  1. 역할: 소비자가 아니면 403 `CONSUMER_ONLY`, 토큰 없음 401.
  2. 소비자 상태: 행 없음 401 `UNAUTHORIZED`, 탈퇴 403 `ACCOUNT_WITHDRAWN`.
  3. 형식: 경로의 `worldCupId`, 본문의 `id`·`winnerProductId`(uuid)·`occurredAt`. 틀린 항목을 모두 모아 400 `INVALID_INPUT`의 `details.fields`(항목 이름 `worldCupId`·`id`·`winnerProductId`·`occurredAt`). 본문이 없거나 JSON 객체가 아니면 세 필드가 모두 빠진 것이다. JSON이 아니면 공통 400 `INVALID_INPUT`(필드 없음).
  4. **중복**: 같은 `id`가 이미 있으면 202 `{ saved: [], duplicates: [id] }`. 월드컵·우승 상품·소비자는 보지 않는다.
  5. 월드컵: 없으면 404 `WORLD_CUP_NOT_FOUND`, 닫혔으면 409 `WORLD_CUP_CLOSED`(새 코드). 월드컵 행을 `for share`로 잠그고 읽는다(아래 "닫힘 경쟁").
  6. 우승 상품: 이 월드컵의 후보가 아니면 400 `INVALID_INPUT`(`details.fields`에 `winnerProductId`). 다른 월드컵의 후보·후보 아닌 상품·없는 상품을 구분하지 않는다.
  7. 저장: `WorldCupResultRepository.insertIfAbsent`. 새로 넣으면 202 `saved`, 같은 id가 그 사이 들어가 건너뛰면 202 `duplicates`.
- **중복 판정이 월드컵 확인보다 먼저다**(위 4가 5보다 앞). 공통 ADR-026 결정 1(이미 저장된 id는 내용을 비교하지 않고 `duplicates`)과 행동 이벤트의 선례(`2026-11-03-event-duplicate-before-product-check.md`: 상품을 내린 뒤 재전송해도 400이 아니라 중복)를 따른다. 결정되는 경우:
  - **이미 저장된 id인데 지금은 월드컵이 닫혔다 → 202 `duplicates`.** 응답을 못 받고 재시도한 요청이 그 사이 월드컵이 닫혀 409를 받으면 클라이언트가 "저장 실패"로 오해한다. 저장은 이미 되었으므로 성공(중복)으로 알린다. 닫힌 월드컵에 **새 id**를 보내면 409다.
  - 이미 저장된 id를 **없는 월드컵 경로**로 보내도 202 `duplicates`다(404가 아니다). 새 id는 404다.
  - **다른 월드컵·다른 소비자의 같은 id**도 `duplicates`이고 처음 행(처음 월드컵·소비자·우승 상품·시각)은 바뀌지 않는다. 내용을 비교하지 않는 것이 ADR-026 결정이다. uuid는 추측할 수 없어 다른 소비자의 결과 존재를 알아내는 통로가 되지 않는다.
  - 같은 id를 동시에 여러 번 보내도 `insert … on conflict (id) do nothing`이라 한 번만 저장되고 나머지는 `duplicates`다(테스트: 4개 스레드).
- **서버가 채우는 값**: `consumerId`는 토큰의 소비자 계정, `ageGroup`·`gender`는 그 소비자 행에서(행동 이벤트 저장이 읽는 방식과 같다), `receivedAt`은 DB 기본값. 클라이언트가 같은 이름의 값을 보내도 읽지 않는다.
- **`occurredAt`은 행동 이벤트와 같은 규칙**이다: 시간대(Z 또는 오프셋)가 있는 ISO 8601 문자열, UTC 연도 0001~9999(timestamptz에 넣을 수 없는 시각이 500이 되지 않게 거른다). **미래 시각도 받는다**(업무상 제한이 아니라 저장할 수 있는 시각인지만 본다). 시간대 없는 시각·날짜만·숫자는 400이다.
- **닫힘 경쟁: 저장 트랜잭션이 월드컵 행을 `for share`로 읽는다.** 월드컵 상태를 평범하게 읽으면 "진행 중"을 읽은 뒤 월드컵을 닫는 요청(`CompanyWorldCupQuery.close`의 조건부 UPDATE)이 끼어들어 닫힌 뒤에 결과가 저장될 수 있다(스키마 ADR (c): 복합 외래 키는 열림 여부를 보지 않는다). 그래서 `WorldCupResultQuery.lockTarget`이 `select … from "worldCup" … for share of w`로 월드컵 상태와 우승 상품이 후보인지를 한 번에 읽는다. 이 잠금은 저장이 커밋될 때까지 유지되므로:
  - 닫기 UPDATE는 진행 중인 저장 트랜잭션이 끝나기를 기다린다. 결과가 닫힌 시각 **전에** 저장되고(`receivedAt` ≤ `closedAt`), 닫힌 뒤에 저장되는 결과는 없다.
  - 닫기가 먼저 시작되어 아직 커밋 전이면 저장 요청은 그 커밋을 기다렸다가 닫힌 상태를 읽어 409 `WORLD_CUP_CLOSED`로 거절한다.
  - 같은 월드컵에 결과를 저장하는 요청끼리는 공유 잠금이라 서로 기다리지 않는다. 닫기는 저장이 끝날 때까지 잠깐 늦어질 뿐이고 기다리는 시간은 저장 한 번(수 ms)이다.
  - 중복 판정(`exists`)은 잠그지 않는다. 이미 저장된 id는 월드컵 상태와 상관없이 202이기 때문이다.
  - 테스트: `WorldCupResultApiTests`의 `closeWaitsForSaveInProgress`(저장 트랜잭션을 열어 둔 채 닫기가 끝나지 않음을 확인)·`saveWaitsForCloseInProgress`(닫기 트랜잭션을 열어 둔 채 저장이 기다렸다가 409). `for share`를 빼면 두 테스트가 실패한다.
- **후보 아닌 상품은 사전 검사로 400을 먼저 준다.** 복합 외래 키(`(worldCupId, winnerProductId) → worldCupCandidate`)가 DB에서도 막지만 그 위반은 500이 되므로 위 `lockTarget` 조회로 먼저 거른다. 후보 확인과 저장 사이에 후보가 바뀌는 경쟁 상황에서 나는 `DataIntegrityViolationException`은 **제약 이름이 `worldCupResult_worldCupId_winnerProductId_fkey`일 때만** 같은 400(`winnerProductId`)으로 바꾸고(`WorldCupResultConstraints.isWinnerNotCandidate`: 원인 `SQLException`의 SQLSTATE 23503과 메시지의 따옴표 친 제약 이름), 소비자 외래 키(`worldCupResult_consumerId_fkey`)·CHECK 같은 다른 제약 위반은 입력 오류가 아니라 서버 문제이므로 다시 던져 500으로 남긴다(후보 삭제 API가 없어 복합 외래 키 위반도 실제로는 거의 없다). 제약 이름별 단위 테스트(`WorldCupResultServiceTests`)와 실제 DB가 던지는 예외 확인(`WorldCupResultInsertTests`)이 있다. 원인 예외 메시지는 요청 값이 들어갈 수 있어 응답에 싣지 않는다.
- 우승 상품이 내려가 있어도(hidden) 후보이고 월드컵이 열려 있으면 받는다(위 3의 내려간 후보 처리와 같은 이유).
- 같은 소비자가 같은 월드컵을 여러 번 마칠 수 있고, id가 다르면 각각 저장한다(스키마가 소비자·월드컵 `UNIQUE`를 두지 않는다, 기업 월드컵 `completedCount`도 각각 센다).
- **`behaviorEvent`·`POST /events`·대시보드 집계는 바꾸지 않는다(BR-012).** 우승 결과는 `worldCupResult`에만 저장하고 행동 이벤트에 행을 더하지 않는다. `POST /events`는 `impression`·`product_view`·`cart_add`만 받고(가상 구매는 가상 주문 API) 월드컵 이벤트 종류를 만들지 않았다. 테스트가 결과 저장 뒤 `behaviorEvent` 행 수가 그대로임과 월드컵 이벤트 종류 거부를 확인한다.
- **저장 응답은 201이 아니라 202다.** 행동 이벤트 수집과 같이 "받았다(저장 또는 이미 저장됨)"를 뜻하고 두 경우를 `saved`·`duplicates`로 나눈다.

### 5. 새 ErrorCode
| 코드 | 상태 | 메시지(화면에 보인다) |
|---|---|---|
| `WORLD_CUP_CLOSED` | 409 | 종료된 월드컵이라 결과를 저장할 수 없습니다. |

`WORLD_CUP_NOT_FOUND`는 ROC-287에서 만든 코드를 그대로 쓴다. 공통 `CONFLICT` 뒤에 두어 `fromStatus(409)`는 `CONFLICT`를 고른다(`ErrorCodeTests`). 후보가 아닌 상품·형식 오류는 새 코드를 만들지 않고 공통 `INVALID_INPUT`이다(Jira 본문).

### 6. 목록 대표 상품 `coverProducts` (ROC-323)
소비자 목록 카드에 월드컵의 대표 이미지 2개를 보여 주기 위해 목록 항목에 `coverProducts`를 더한다. 대진 조회(`GET /world-cups/{id}`)와 기업 월드컵 목록은 바꾸지 않는다.

- **모양**: `coverProducts: [{ id, name, imageUrl }, { id, name, imageUrl }]`. 항목마다 키가 항상 있다. 필드는 세 개뿐이고 가격·단위·브랜드·회사명·상품 유형은 싣지 않는다(BR-003). `imageUrl`은 장보기·대진 후보와 같은 규칙(`ImageStorage.publicUrl(storageKey)`, 상품 대표 이미지)이다. 기존 필드(`id`, `title`, `description`, `roundSize`)는 그대로다.
- **2개를 고르는 방법(저장하지 않고 월드컵 id로 계산)**: 그 월드컵 후보 중 `md5("worldCupId"::text || "productId"::text)`(16진 문자열) 오름차순 앞 2개, 같으면 상품 id 순이다. 배열 순서도 이 순서로 고정한다(첫째가 왼쪽, 둘째가 오른쪽이고 매번 같다).
  - 같은 월드컵은 언제 몇 번을 조회해도(커서 페이지·다른 소비자 포함) 같은 2개를 같은 순서로 받는다. 후보가 같아도 월드컵 id가 다르면 조합이 다르다(월드컵마다 다른 표지). 월드컵 id·상품 id는 바뀌지 않으므로 값이 시간에 따라 흔들리지 않는다.
  - 정렬은 `collate "C"`(문자 코드 순)다. 해시가 16진 문자열이라 DB 언어 설정(collation)에 따라 순서가 달라질 수 있어, 랭킹의 이름 순 정렬(`2026-11-12-world-cup-ranking-api.md`)처럼 언어 설정과 무관하게 고정했다. md5는 보안이 아니라 id를 시드로 한 결정적 섞기로만 쓴다.
  - 후보 상품이 내려가(hidden) 있어도 대진과 같이 후보로 센다(조회는 상품 상태를 보지 않는다, 위 3). 내린 상품이 든 월드컵은 ROC-299가 닫아 목록에서 빠지므로 보통은 생기지 않는다.
- **쿼리 수**: 월드컵 수와 무관하다. 목록 쿼리(한 행 더 읽기) 뒤에, 그 페이지 월드컵 id 전체로 `row_number() over (partition by 월드컵 order by 해시, 상품 id)` 순위가 2 이하인 후보를 한 번에 읽는다(`ConsumerWorldCupQuery.findCoverProducts`). 후보 8개 × 페이지 크기(최대 100)만 읽어 `worldCupCandidate` 기본 키로 충분하다. 테스트가 JDBC 문장 수를 세어 페이지 크기 1과 10의 쿼리 수가 같은지 확인한다.
- **후보가 2개 미만이면** 있는 만큼만 준다(1개면 1개, 없으면 빈 배열). 월드컵은 후보 8개로만 만들어져 정상 데이터에서는 생기지 않으므로 오류로 만들거나 월드컵을 목록에서 숨기지 않는다.
- **저장하지 않고 계산한 이유**: (1) 이미 열려 있는 월드컵도 마이그레이션이나 데이터 보정 없이 바로 적용된다(스키마 변경 없음, V1~V17 그대로, 옛 인스턴스와 함께 떠 있어도 안전). (2) 표지를 따로 저장하면 후보가 바뀌거나 상품이 지워질 때 표지와 후보가 어긋날 수 있는데, 계산하면 항상 후보에서만 나온다. (3) 월드컵을 만드는 API(기업 월드컵 등록)와 요청 모양을 바꾸지 않는다.
- **기업이 표지를 직접 고르는 기능이 필요해지면**: `worldCup`에 표지 상품 컬럼(후보 복합 외래 키로 후보임을 보장)을 새 마이그레이션으로 더하고, 값이 있으면 그것을, 없으면(기존 월드컵) 위 계산을 쓴다. 이 계산은 그때 기본값으로 남는다.

## 고려한 대안
- **운영자도 조회 허용(장보기 `/products`처럼)**: Jira 본문이 소비자 전용이라고 정했다. 운영자는 별도 API가 맡는다.
- **목록·상세에서 `organizer`를 유지**: Jira 최신 본문이 뺐고 BR-003과 맞는다.
- **내려간 후보를 대진에서 빼거나 월드컵을 목록에서 숨김**: 8개가 깨지고(7개 이하 대진) 월드컵마다 후보 상태를 읽어야 한다. 월드컵을 닫는 일은 ROC-299가 상품을 내릴 때 한다.
- **섞기를 DB(`order by random()`)로**: 8행이라 서버에서 섞는 것이 간단하고, 난수원을 주입해 테스트로 순서를 고정할 수 있다.
- **섞은 순서를 서버에 저장해 같은 소비자에게 같은 순서를 줌**: 대진 상태를 서버가 갖지 않는다는 ADR-070과 맞지 않는다. 화면이 한 판 동안 받은 순서를 유지한다.
- **이미 저장된 id이면서 닫힌 월드컵이면 409**: 재시도가 안전하지 않다(성공한 저장을 실패로 오해). 위 이유로 `duplicates`를 골랐다.
- **월드컵 확인(404·409) 뒤에 중복 판정**: 위와 같은 이유로 버렸다. 행동 이벤트가 상품 확인보다 중복 판정을 먼저 하는 선례와 맞춘다.
- **후보가 아닌 상품을 복합 외래 키 위반(500)에 맡김**: 사전 검사로 400을 준다. 위반은 경쟁 상황용으로 같은 400으로 바꾼다.
- **후보 아님에 새 오류 코드**(예: `INVALID_WORLD_CUP_WINNER`): Jira 본문이 `INVALID_INPUT`이라고 했고 프론트가 `details.fields`로 구분할 수 있다.
- **대표 상품을 `worldCup` 컬럼에 저장(ROC-323)**: 기존 월드컵은 마이그레이션이나 보정이 필요하고, 표지와 후보가 어긋날 수 있으며, 등록 API도 바뀐다. 표지 직접 고르기가 필요해질 때 하기로 했다(위 6).
- **대표 상품을 `order by random()`·요청마다 무작위로(ROC-323)**: 새로고침마다 표지가 바뀌어 카드가 흔들리고, 같은 월드컵을 보는 소비자마다 다른 이미지가 보인다. 고정된 계산을 골랐다.
- **후보 상품 id 순 앞 2개로(ROC-323)**: 쿼리는 더 단순하지만 후보가 같은 월드컵이 모두 같은 표지가 되고 상품 id가 작은 상품이 늘 앞에 선다. 월드컵 id를 섞은 해시 순서로 월드컵마다 조합을 다르게 했다.
- **월드컵마다 대표 상품 쿼리(ROC-323)**: 페이지 크기만큼 쿼리가 늘어난다(N+1). 페이지 월드컵 id 전체로 한 번에 읽는다.
- **결과 저장을 201로**: 행동 이벤트와 같은 `saved`·`duplicates` 응답이고 이미 있는 경우도 같은 상태여야 하므로 202다.
- **같은 소비자의 한 월드컵 결과를 한 건으로 제한**: 스키마가 막지 않고 Jira·ADR-070에 규칙이 없다(아래 "확인 필요").

## 영향
- 바뀌는 것: backend `worldcup`(`controller/ConsumerWorldCupController`·`WorldCupResultController`, `service/ConsumerWorldCupService`·`WorldCupResultService`·`WorldCupResultRequest`·`WorldCupIds`(월드컵 ID 형식 검사 공용), `persistence/ConsumerWorldCupQuery`·`WorldCupResultQuery`(결과 저장 전 확인, `for share`)·`WorldCupResultConstraints`, `dto` 6개, `WorldCupConfig`), `RoleAccessRules.CONSUMER_ONLY_PATHS`에 `/world-cups/**`, `ErrorCode.WORLD_CUP_CLOSED`, 테스트(`ConsumerWorldCupApiTests`·`WorldCupResultApiTests`·`WorldCupResultInsertTests`·`ConsumerWorldCupServiceTests`·`WorldCupResultServiceTests`·`RoleAccessApiTests` 행·`ErrorCodeTests`), README, `2026-10-29-confluence-spec-gaps.md`, `2026-10-29-role-access-rules.md`의 경로 표.
- 바꾸지 않은 것: V1~V14(스키마·인덱스), `behaviorEvent`·`POST /events`·대시보드 집계, 기업 월드컵 API, `WorldCupResultRepository`·월드컵 엔티티, `ShoppingProductCursor`(재사용만).
- 배포: 새 표·컬럼이 없다. 옛 인스턴스와 함께 떠 있어도 새 경로를 부르지 않아 실패하지 않는다.
- frontend: 월드컵 목록은 `nextCursor`가 `null`이 아니면 그대로 다음 `cursor`로 보낸다. 상세에서 받은 `candidates` 순서를 한 판 동안 유지하고(다시 받으면 섞인다) 앞 두 후보로 첫 경기를 연다. 결과는 판이 끝날 때 한 번 보낸다: `id`는 브라우저가 만든 uuid이고 응답을 못 받았을 때만 같은 `id`로 다시 보낸다. 202는 `saved`든 `duplicates`든 성공으로 다룬다. 409 `WORLD_CUP_CLOSED`는 종료 안내, 404 `WORLD_CUP_NOT_FOUND`는 없는/내려간 월드컵 안내로 보낸다. 기업·운영자 토큰으로 부르면 403 `CONSUMER_ONLY`다.
- 수정해야 할 문서(다른 사람 문서라 목록만): 백엔드 API 명세서에 월드컵 소비자 절(조회 2개, 결과 저장 1개, 오류 `WORLD_CUP_CLOSED`) 추가([2026-10-29-confluence-spec-gaps.md](2026-10-29-confluence-spec-gaps.md)에 행을 더했다), 공통 ADR-070에 `organizer` 제거·소비자 전용 범위·내려간 후보 처리·중복 판정 순서 반영 여부 확인, 백엔드 API 명세서 §3 역할별 사용 범위 표에 "상품 월드컵(소비자 전용)" 행 추가.
- ROC-323 `coverProducts`로 바뀌는 것: `dto/ConsumerWorldCupListItem`·`WorldCupCoverProduct`(새로 만듦, 대진 응답의 `ConsumerWorldCupItem`은 그대로), `ConsumerWorldCupListResponse`, `ConsumerWorldCupService.list`, `ConsumerWorldCupQuery.findCoverProducts`, 테스트(`ConsumerWorldCupCoverApiTests` 신설, `ConsumerWorldCupApiTests`의 항목 필드 검증). 스키마·마이그레이션은 없다. frontend는 항목의 `coverProducts` 배열 순서 그대로 왼쪽·오른쪽에 그리면 된다(길이가 2 미만일 수 있다고 가정하고 빈 칸을 처리).
- TC 시나리오 없음: ROC-288 — 소비자 월드컵 조회, ROC-289 — 우승 결과 저장, ROC-323 — 월드컵 목록 대표 이미지.

## 확인 필요
- 공통 ADR-070은 제안 상태다. 확정되면서 경로·필드·오류 코드가 바뀌면 이 API를 고친다(표·컬럼이 바뀌면 V13·V14를 고치지 않고 새 버전 파일).
- 운영자가 소비자 월드컵 목록·상세를 볼 수 없다(403 `CONSUMER_ONLY`). ROC-316 이후 운영자 월드컵은 없다(ROC-298은 취소됨). 운영자가 월드컵을 다루는 경로가 새로 생기면 `RoleAccessRules`를 바꿔야 한다.
- 같은 소비자의 같은 월드컵 반복 제출을 막지 않는다(id가 다르면 모두 저장). 랭킹에서 소비자당 한 표로 셀지 모든 결과를 셀지는 랭킹 API 작업에서 정한다. 막으려면 `(worldCupId, consumerId)` UNIQUE를 새 마이그레이션으로 더하고 오류 코드를 정해야 한다.
- 내려간(hidden) 상품이 든 월드컵은 상품을 내릴 때 ROC-299가 같은 트랜잭션에서 닫는다(`2026-11-12-world-cup-auto-close.md`). 그래서 닫힌 월드컵은 목록·상세에 나오지 않고 결과 저장은 409이다. ROC-299 배포 전에 이미 열려 있던 월드컵은 닫히지 않으므로 그런 데이터가 있으면 자동 닫기 ADR의 "확인 필요"에 적은 SQL로 한 번 닫는다.
- 조회 두 개는 소비자 상태(탈퇴)를 보지 않는다(장보기 조회와 같다). 탈퇴한 소비자가 남은 토큰으로 조회할 수 있고 결과 저장만 403이다.
- 결과 저장에 요청 횟수 제한이 없다. 한 소비자가 서로 다른 id로 반복 전송하는 것을 막지 않는다.

- 대표 상품 `coverProducts`(ROC-323)는 후보 상품이 내려가(hidden) 있어도 후보로 센다(대진과 같다). 내려간 상품의 이미지가 목록 카드에 나올 수 있는데, 그런 월드컵은 ROC-299가 닫으므로 보통은 없다(ROC-299 배포 전에 열려 있던 월드컵 제외). 후보가 2개 미만이면 있는 만큼만 준다(정상 데이터에서는 없음). 표지를 기업이 직접 고르는 기능은 아직 없고, 필요해지면 컬럼 저장 방식으로 바꾼다(위 6).