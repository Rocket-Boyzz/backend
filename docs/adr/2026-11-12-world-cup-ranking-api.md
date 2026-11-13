# 월드컵 우승 랭킹 API: 후보 8개를 우승 수 순으로 순번 매기고, 닫힌 월드컵도 보여 주며, 비율은 서버가 소수 첫째 자리로 계산

- 상태: 확정 (저장소 결정. 근거인 공통 ADR-070은 아직 제안)
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-290(이 작업), 선행 ROC-286(표)·287(기업 API)·288·289(소비자 API), ROC-299(상품이 내려가면 그 상품이 든 월드컵 처리), 공통 ADR-070 결정 12·13(2026-11-12, 제안), `2026-11-12-world-cup-schema.md`, `2026-11-12-company-world-cup-api.md`, `2026-11-12-consumer-world-cup-api.md`("확인 필요" 세 번째 항목: 랭킹에서 소비자당 한 표인지), `2026-10-29-role-access-rules.md`, `2026-10-29-confluence-spec-gaps.md`

## 배경
소비자가 월드컵을 마치면 우승 결과가 `worldCupResult`에 쌓이고, 이 결과를 후보별 우승 수로 모아 소비자와 기업에게 랭킹으로 돌려준다. 공통 ADR-070 결정 12·13과 Jira ROC-290은 경로·응답 필드·집계 방식을 정했지만 아래는 정하지 않았다: `rank`가 동점을 어떻게 다루는지, 동점의 2차 정렬, `winRate`의 형식과 결과가 0건일 때 값, 소비자가 닫힌 월드컵의 랭킹을 보는지, 정지 기업이 조회할 수 있는지, 같은 소비자의 반복 제출을 한 표로 세는지. 저장소 선례(기업 월드컵 목록·내리기, 소비자 월드컵 조회, 대시보드 전환율)를 따라 정했다.

## 결정

### 엔드포인트 (모두 `/api/v1` 아래)
| 요청 | 호출자 | 성공 응답 |
|---|---|---|
| `GET /world-cups/{worldCupId}/ranking` | 소비자 전용 | 200 `{ completedCount, items: [{ rank, product: { id, name, imageUrl }, winCount, winRate }] }` |
| `GET /company/world-cups/{worldCupId}/ranking` | 기업(자사 월드컵만) | 위와 같은 모양·같은 값 |

```json
{
  "completedCount": 8,
  "items": [
    { "rank": 1, "product": { "id": "…", "name": "고소 누룽지칩", "imageUrl": "https://…/product-images/….png" }, "winCount": 3, "winRate": 37.5 },
    { "rank": 2, "product": { "id": "…", "name": "바삭 김부각", "imageUrl": "…" }, "winCount": 3, "winRate": 37.5 },
    { "rank": 3, "product": { "id": "…", "name": "달콤 고구마말랭이", "imageUrl": "…" }, "winCount": 1, "winRate": 12.5 },
    { "rank": 4, "product": { "id": "…", "name": "쫄깃 육포", "imageUrl": "…" }, "winCount": 1, "winRate": 12.5 },
    { "rank": 5, "product": { "id": "…", "name": "담백 쌀과자", "imageUrl": "…" }, "winCount": 0, "winRate": 0.0 }
  ]
}
```
(예시는 줄여서 5개만 적었다. 실제 `items`는 항상 후보 8개다.)

### 1. 집계
- **`completedCount`는 그 월드컵의 `worldCupResult` 행 수**다. 같은 소비자가 같은 월드컵을 여러 번 마쳐도 판마다 각각 센다(소비자당 한 표로 제한하지 않는다: `2026-11-12-consumer-world-cup-api.md`가 랭킹 작업에서 정하라고 남긴 항목의 답). 스키마가 `(worldCupId, consumerId)`를 `UNIQUE`로 막지 않고 결과 저장 API가 반복을 받으므로, 랭킹도 받은 만큼 센다.
- **후보 8개를 모두 돌려준다.** 우승이 0회인 후보도 `winCount` 0으로 나온다. 후보 표(`worldCupCandidate`)를 기준으로 우승 결과를 `left join`한다.
- **SQL 한 번에 집계한다**(`WorldCupRankingQuery.findRows`): 후보 `join` 상품·대표 이미지, `left join` 우승 결과(`worldCupId`·`winnerProductId`로, V13 인덱스 `worldCupResult_worldCupId_winnerProductId_idx` 사용), 후보별 `group by`, 정렬까지 DB가 한다. 후보마다 따로 세지 않으므로 N+1이 없다. 월드컵이 있는지 확인하는 조회가 별도로 한 번 더 있다(없는 월드컵 404와 후보가 없는 월드컵을 구분하기 위해서다).
- **`completedCount`는 후보별 `winCount`의 합으로 구한다**(쿼리를 한 번 더 하지 않는다). 우승 결과의 `(worldCupId, winnerProductId)`가 후보 표를 가리키는 복합 외래 키라서 모든 결과가 어느 후보의 우승 수에 들어가므로, 합은 그 월드컵의 결과 행 수와 항상 같다.
- 내려간(hidden) 상품도 후보 행이 있으면 이름·이미지 그대로 포함한다(대진 조회와 같다. 상품을 내릴 때 ROC-299가 그런 월드컵을 닫지만 닫힌 월드컵의 랭킹은 계속 보인다).

### 2. 정렬과 `rank`
- 정렬은 `winCount` 내림차순, 같으면 **상품 이름 오름차순**, 이름까지 같으면 **상품 id 오름차순**이다. 마지막 id 기준은 결과를 결정적으로 만들려는 것이다(같은 입력은 항상 같은 순서).
- **`rank`는 정렬된 순번 1~8**이다. 우승 수가 같아도 같은 순위를 주지 않고 이름 순으로 1, 2, 3…이다(위 예시의 1위와 2위처럼). 이름 순이 정렬 규칙의 일부라서 순서가 곧 순위다. 화면이 공동 순위를 보여 주려면 `winCount`가 같은지 비교하면 된다.
- **이름 순은 문자 코드 순**이다(`p.name collate "C"`). 데이터베이스의 언어 설정(collation)을 따르면 한글·영문 대소문자·기호의 순서가 서버 환경마다 달라져 같은 월드컵의 `rank`가 배포마다 바뀔 수 있다. 한글 이름끼리는 코드 순이 가나다순이고, 영문은 대문자가 소문자보다 앞이며, 숫자는 영문·한글보다 앞이다(`1상품` < `A상품` < `a상품` < `가상품`). 이름은 공백·기호를 무시하거나 대소문자를 합치는 정규화를 하지 않는다.
- 상품 id는 DB의 uuid 순서(부호 없는 바이트 순, 소문자 16진 문자열 순과 같다)다.

### 3. `winRate`
- `winCount ÷ completedCount × 100`을 **소수 첫째 자리까지 한 번만 `HALF_UP`으로 반올림**한 퍼센트다(1/3 → 33.3, 2/3 → 66.7, 1/8 → 12.5). `BigDecimal`로 계산해 부동소수점 오차가 없다. 전환율(0~1 비율, 소수 셋째 자리)과 단위가 다르다: 이 값은 화면에 그대로 `37.5%`로 쓰라고 퍼센트로 주고, 서버가 계산한다(CLAUDE.md "비율은 서버가 계산").
- **JSON 숫자**다(`37.5`, 문자열이 아니다). 소수 자리는 항상 한 자리로 고정해 `100.0`·`0.0`으로 나간다(`BigDecimal.setScale(1)`).
- **`completedCount`가 0이면 모든 항목의 `winRate`가 `0.0`이다**(0으로 나누지 않고 `null`도 아니다). 후보 8개는 이름 순으로 `rank` 1~8이다.

### 4. 권한과 확인 순서
- **소비자 `GET /world-cups/{id}/ranking`**: 기존 `/world-cups/**` 경로 규칙을 그대로 쓴다(`RoleAccessRules.CONSUMER_ONLY_PATHS`는 바꾸지 않았다). 토큰이 없으면 401 `UNAUTHORIZED`, 기업·운영자는 403 `CONSUMER_ONLY`. 소비자 계정 상태(탈퇴)는 조회 API라 보지 않는다(대진 조회와 같다). 형식이 틀린 id는 400 `INVALID_INPUT`(`details.fields`에 `worldCupId`), 없는 월드컵은 404 `WORLD_CUP_NOT_FOUND`.
- **기업 `GET /company/world-cups/{id}/ranking`**: `/company/**` 규칙으로 기업이 아니면 403 `FORBIDDEN`·토큰 없으면 401. 이어서 기업 목록·후보 조회와 같은 `ActiveCompanyGuard` → 토큰의 기업 계정이 없으면 401 `UNAUTHORIZED` → **정지 기업은 403 `ACCOUNT_SUSPENDED`**(조회 API 선례. 내리기만 정지 기업에 열려 있다) → 형식 틀린 id 400 `INVALID_INPUT` → 없는 월드컵 404 `WORLD_CUP_NOT_FOUND` → 다른 기업의 월드컵 403 `FORBIDDEN_COMPANY`(`Ownership.requireOwnedBy`). 400 → 404 → 403 순서는 기업 월드컵 내리기와 같다. 정지 확인이 형식 확인보다 먼저다(목록과 같다).
- **소유를 확인하기 전에는 랭킹을 읽지 않는다.** 남의 월드컵의 403 응답에는 월드컵 내용(후보 이름·우승 수)이 없다. 월드컵은 기업만 만들므로(ROC-316, V15) 다른 기업의 월드컵은 모두 같은 403이고 누가 만든 월드컵인지 알려 주지 않는다.
- **닫힌(closed) 월드컵도 랭킹을 볼 수 있다**(소비자·기업 모두 200). 소비자의 대진 조회(`GET /world-cups/{id}`)는 닫힌 월드컵을 없는 월드컵과 같은 404로 숨기지만, 랭킹은 끝난 월드컵의 결과를 보여 주는 화면이라 숨기지 않는다. 없는 월드컵만 404다.

### 5. 응답에 싣지 않는 것
- 소비자와 기업 응답이 같은 모양이고 **회사명·브랜드·상품 유형(`productType`)·소유 기업 ID·주최자·상품 설명·가격은 싣지 않는다**(BR-003: 소비자에게 어느 회사의 테스트 상품인지 알리지 않는다). 기업에게도 소비자와 같은 응답을 주어 한 응답 모양만 유지한다.
- 개인을 식별할 수 있는 정보(소비자 ID·연령대·성별)는 싣지 않는다. 기업에는 집계 단위만 준다.
- **대시보드 지표(`/company/products/{id}/metrics`)·AI 인사이트 입력에는 월드컵 우승 수를 넣지 않는다**(BR-012). 이 작업은 그 코드를 바꾸지 않았고, 우승 결과·랭킹 조회가 한 상품의 지표 값을 바꾸지 않는다는 회귀 테스트를 두었다(`WorldCupRankingApiTests.dashboardMetricsAreUnchanged`).

## 고려한 대안
- **동점에 같은 순위(1, 1, 3 또는 1, 1, 2)**: Jira·ADR-070이 이름 순 정렬을 규칙으로 정했으므로 순서가 순위다. 공동 순위는 화면이 `winCount` 비교로 만들 수 있다.
- **소비자당 한 표(가장 최근 결과 하나만 세기)**: 스키마·결과 저장 API가 반복을 막지 않고, 소비자별로 하나를 고르려면 집계가 복잡해진다. 한 소비자의 반복 제출이 랭킹을 왜곡할 수 있다는 점은 "확인 필요"에 남긴다.
- **우승 0회 후보를 빼고 우승한 후보만 보여 줌**: Jira가 후보 8개 모두를 요구했다. 랭킹 화면이 항상 8칸이다.
- **소비자에게 닫힌 월드컵 랭킹은 404**: 대진 조회와 맞출 수 있지만 끝난 월드컵의 결과를 소비자가 볼 수 없게 되고 Jira가 닫힌 월드컵도 조회 가능하다고 했다.
- **정지 기업도 랭킹 조회 허용**: 내리기는 노출을 줄이는 멱등 동작이라 열어 두었지만, 랭킹은 기업이 정보를 읽는 조회라 목록·후보 조회와 같이 막는다.
- **`winRate`를 0~1 비율·소수 셋째 자리(전환율처럼)로**: 화면 표기가 퍼센트이고 Jira 예시(37.5)가 퍼센트다. 두 값의 단위가 달라 헷갈릴 수 있으므로 필드 이름이 `conversionRate`가 아니라 `winRate`다.
- **`completedCount` 0일 때 `winRate`를 `null`**: 프론트가 매번 null을 처리해야 한다. `0.0`이면 같은 모양으로 그린다.
- **이름 순을 DB 기본 collation으로**: 환경마다 순서가 달라진다. 8행이라 자바에서 정렬해도 되지만 정렬·순번을 한 SQL에서 끝내려고 `collate "C"`를 택했다.
- **`completedCount`를 `count(*)` 서브쿼리로 따로 읽음**: 복합 외래 키 덕분에 우승 수의 합과 항상 같아 쿼리를 늘릴 이유가 없다.
- **랭킹을 캐시·미리 집계**: 월드컵 하나의 결과 수가 많지 않고 인덱스로 센다. 대시보드 지표 API의 3초 제한 대상도 아니다. 느려지면 그때 고려한다.

## 영향
- 바뀌는 것: backend `worldcup`(`controller/ConsumerWorldCupController`·`CompanyWorldCupController`에 `ranking` 메서드, `service/WorldCupRankingService`, `persistence/WorldCupRankingQuery`, `dto/WorldCupRankingResponse`·`WorldCupRankingItem`·`WorldCupRankingProduct`).
- 바꾸지 않은 것: V1~V14(스키마·인덱스), `RoleAccessRules`, 결과 저장·월드컵 조회·기업 월드컵 API, 대시보드 지표·AI 인사이트·`behaviorEvent`·`POST /events`(BR-012).
- 배포: 새 표·컬럼이 없고 새 경로만 더한다. 옛 인스턴스와 함께 떠 있어도 실패하지 않는다.
- frontend: 랭킹 화면은 `items`를 받은 순서대로(`rank` 순) 그리면 된다. 공동 순위가 필요하면 `winCount`가 같은 항목을 묶는다. `winRate`는 퍼센트 숫자라 `${winRate}%`로 쓴다. 기업 화면은 월드컵 목록(`GET /company/world-cups`)의 `completedCount`가 0이면 랭킹이 모두 0.0임을 안내한다. 닫힌 월드컵도 랭킹을 부를 수 있다.
- 수정해야 할 문서(다른 사람 문서라 목록만): 백엔드 API 명세서에 월드컵 랭킹 절(소비자·기업 2개) 추가([2026-10-29-confluence-spec-gaps.md](2026-10-29-confluence-spec-gaps.md)에 행을 더했다), 공통 ADR-070 결정 12·13에 `rank` 순번·`winRate` 형식과 0건 처리·동점 2차 정렬·소비자 닫힌 월드컵 조회·정지 기업 반영 여부 확인.
- TC 시나리오 없음: ROC-290 — 월드컵 우승 랭킹.

## 확인 필요
- 공통 ADR-070은 제안 상태다. 확정되면서 경로·필드가 바뀌면 이 API를 고친다.
- 같은 소비자의 반복 제출을 모두 세므로 한 소비자가 서로 다른 `id`로 반복 전송하면 랭킹이 한쪽으로 쏠릴 수 있다. 결과 저장에 요청 횟수 제한이 없다(소비자 월드컵 ADR "확인 필요"). 소비자당 한 표로 세려면 `(worldCupId, consumerId)` UNIQUE를 새 마이그레이션으로 더하고 결과 저장의 오류 코드를 정해야 한다.
- 내려간(hidden) 상품이 든 월드컵은 ROC-299가 닫지만 닫힌 월드컵의 랭킹은 계속 보이므로 내려간 상품의 이름·이미지도 랭킹에 그대로 나온다(ROC-299에서 가리지 않기로 했다, `2026-11-12-world-cup-auto-close.md` 결정 6). 기업이 내린 이유가 이름·이미지 노출 중단이라면 랭킹에서도 가려야 하므로 정책이 정해지면 고친다.
- 운영자는 소비자 랭킹을 볼 수 없다(403 `CONSUMER_ONLY`). 기업 랭킹도 운영자가 열 수 없다(403 `FORBIDDEN`). ROC-316 이후 운영자 월드컵은 없다(ROC-298은 취소됨). 운영자 랭킹은 만들지 않는다.
- 조회는 소비자 상태(탈퇴)를 보지 않는다. 탈퇴한 소비자가 남은 토큰으로 랭킹을 볼 수 있다(대진 조회와 같다).
- 이름 순이 문자 코드 순이라 영문 대소문자·기호가 섞인 이름은 사전순과 다르게 보일 수 있다. 팀이 가나다·대소문자 무시 순서를 원하면 정렬을 자바(`Collator`)로 옮기거나 정규화한 이름 컬럼이 필요하다.
- 상품 이름이 NFC(조합형 한글)라고 가정한다. NFD(자모 분리)·호환 자모 이름은 문자 코드 순이 가나다 순과 달라지지만, 이름 입력은 정규화하지 않는다(랭킹은 저장된 이름을 그대로 비교한다).
