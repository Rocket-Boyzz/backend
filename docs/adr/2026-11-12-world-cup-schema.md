# 월드컵 표 3개: 우승 결과는 복합 외래 키로 후보만 허용하고, 후보 8개는 DB가 강제하지 않는다

- 상태: 일부 대체됨(결정 1·8의 주최자 종류·기업 짝 CHECK는 V15가 없앴다 → [2026-11-12-world-cup-company-only.md](2026-11-12-world-cup-company-only.md)). 나머지는 확정 (저장소 결정. 근거인 공통 ADR-070은 아직 제안)
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-286(이 작업), ROC-287·288(API·서비스), ROC-299(상품이 내려가면 그 상품이 든 월드컵 찾기), ROC-316(주최자 종류 제거), 공통 ADR-070(2026-11-12, 제안), ADR-004·005·006

## 배경
- 상품 월드컵은 운영자나 기업이(ROC-316에서 기업만으로 정리했다) 후보 상품 8개로 월드컵을 열고, 소비자가 우승 상품을 고르면 그 결과를 모아 랭킹으로 돌려주는 기능이다.
- 공통 ADR-070은 표 3개(`worldCup`·`worldCupCandidate`·`worldCupResult`)만 정하고, 후보 순서·라운드 크기·대결 선택 표는 없앴다. Jira ROC-286 설명에 있던 그 항목은 ADR-070이 우선해 만들지 않았다.
- ADR-070에 없는 세부 결정(외래 키 모양, 후보 8개 검사 위치, 저장 계층)을 정해야 했다.

## 결정
1. **V13** `V13__world_cup.sql`이 표 3개와 인덱스를 만든다. 이름·키·시각·상태 규칙은 ADR-004·005·006과 기존 V1~V12를 따른다.
   - `"worldCup"`: 제목 1~30자·설명 40자 이하 CHECK, 주최자 종류와 기업 ID 짝 CHECK(`worldCup_companyId_check`), 상태와 닫은 시각 짝 CHECK(`worldCup_closedAt_check`). **(V15, ROC-316: 주최자 종류 컬럼과 이 짝 CHECK는 없어지고 `companyId`는 NOT NULL이다. 운영진 월드컵 행이 있으면 V15가 지우지 않고 중단한다. 월드컵은 기업만 만든다.)** 인덱스는 소비자 목록용 `(status, createdAt desc, id desc)`와 기업 목록용 `(companyId, createdAt desc, id desc)`.
   - `"worldCupCandidate"`: 기본 키 `(worldCupId, productId)`, 상품 단독 인덱스(ROC-299).
   - `"worldCupResult"`: id는 브라우저가 만들고 기본값 없음. 연령대·성별 CHECK는 `behaviorEvent`와 같은 현재 값(5구간, 여·남). 랭킹 집계용 인덱스 `(worldCupId, winnerProductId)`.
2. **우승 상품이 그 월드컵의 후보인지는 복합 외래 키**로 강제한다: `("worldCupId", "winnerProductId") → "worldCupCandidate" ("worldCupId", "productId")`. 이 외래 키가 월드컵과 상품의 존재도 보장하므로 `worldCupId`·`winnerProductId` 각각의 단일 외래 키는 두지 않는다. 소비자는 `consumerId` 외래 키로 막는다.
3. **후보 정확히 8개는 DB로 강제하지 않고** 월드컵을 만드는 서비스(ROC-287)가 검사한다. 행 수는 CHECK로 표현할 수 없고, 트리거로 막으면 월드컵과 후보를 한 트랜잭션에 넣는 순서에 얽매인다. 테스트(`candidateCountIsNotEnforcedByDatabase`)가 DB가 개수를 막지 않는다는 것을 고정한다.
4. **제목이 공백만이 아닌지, 앞뒤 공백 정리**는 서비스가 한다. DB CHECK는 저장된 길이(`char_length`)만 본다.
5. **월드컵의 후보가 자사 상품인지**도 서비스가 확인한다. DB는 후보의 주최 기업을 비교하지 않는다.
6. **추가만 하고 고치지 않는 표**(`worldCupResult`)에 UPDATE·DELETE를 막는 DB 장치(트리거·권한)는 두지 않는다. `behaviorEvent`에도 그런 장치가 없고, 저장 코드에 수정·삭제 메서드를 만들지 않는 것으로 지킨다.
7. **저장 계층**(`com.naeilmarket.rocket.worldcup.entity`·`persistence`)은 최소한으로 둔다. API·서비스는 만들지 않는다.
   - `WorldCup`·`WorldCupCandidate`(복합 키 `WorldCupCandidateId`)는 JPA 엔티티와 `JpaRepository`다. 기존 `Company` 등과 같은 방식이고, 컨텍스트가 뜰 때 `ddl-auto=validate`가 매핑을 마이그레이션과 맞춰 본다.
   - `worldCupResult`는 같은 id를 한 번만 저장해야 해서 `WorldCupResultRepository`가 JdbcTemplate으로 `insert ... on conflict (id) do nothing`을 쓴다(`behaviorEvent`·`aiInsight`와 같은 방식). 읽기·집계는 ROC-288에서 필요할 때 더한다.
8. CHECK·외래 키·인덱스 이름은 V6처럼 `<표>_<컬럼>_check`·`_fkey`·`_idx`로 직접 붙인다. 짝 CHECK 두 개는 이름이 같은 컬럼 CHECK보다 먼저(이름순) 검사되므로, 알 수 없는 종류·상태는 짝 CHECK 이름으로 보고된다. (V15 뒤에는 주최자 종류가 없어 상태·닫은 시각 짝 CHECK만 남는다.)
9. 복합 외래 키 이름은 컬럼을 모두 이어 `<표>_<컬럼1>_<컬럼2>_fkey`로 붙인다(`worldCupResult_worldCupId_winnerProductId_fkey`). 단일 컬럼 외래 키는 `<표>_<컬럼>_fkey` 그대로다.

## 고려한 대안
- **`worldCupId`·`winnerProductId` 단일 외래 키 둘 + 서비스 검사**: 우승 상품이 후보가 아니어도 DB가 받는다. 서비스 검사와 저장 사이에 후보가 바뀌는 경우도 막지 못한다.
- **단일 외래 키 둘과 복합 외래 키를 함께 두기**: 같은 것을 세 번 확인해 insert마다 조회가 늘기만 한다.
- **후보 8개를 트리거로 강제**: 월드컵과 후보를 한 트랜잭션에 넣는 순서에 얽매이고(커밋 때 검사하는 지연 제약 트리거가 필요), 오류가 업무 오류가 아니라 DB 오류로 나온다.
- **후보 순서 컬럼·라운드 크기·대결 선택 표**: ADR-070이 없앴다.
- **`worldCupResult`를 JPA 엔티티로 저장**: 할당 id라 `save`가 조회 후 저장이어서 같은 id가 동시에 들어오면 한쪽이 오류가 난다.
- **`consumerId` 인덱스**: 소비자별 결과를 읽는 쿼리가 아직 없어 두지 않았다(아래 확인 필요).

## 영향
- 바뀌는 것: V13, `worldcup` 패키지(`entity` 클래스 4개, `persistence` 클래스 3개), 테스트 `WorldCupMigrationTests`(새)·`WorldCupPersistenceTests`(새)·`SchemaMigrationTests`(표 20개·컬럼 166개·외래 키 32개로 갱신. V15 뒤 컬럼 165개), README의 DB 스키마 절, `docs/db-schema.html`.
- 표 3개가 늘어 표 17개 → 20개, 컬럼 148개 → 166개(8+2+8. V15 뒤 165개), 외래 키 27개 → 32개(worldCup→company, 후보→월드컵·상품, 결과→소비자, 결과→후보 복합 1).
- 옛 인스턴스는 이 표를 읽거나 쓰지 않아 함께 떠 있어도 실패하지 않는다.
- **서비스·후속 작업이 지킬 점**
  - (a) 월드컵을 닫을 때와 시드로 닫힌 월드컵을 넣을 때 `status`와 `closedAt`을 항상 함께 바꾼다(`worldCup_closedAt_check`, ROC-298·299).
  - (b) 우승 결과가 한 건이라도 생긴 월드컵은 복합 외래 키 때문에 후보 삭제·교체와 월드컵 삭제가 DB에서 막힌다. 그래서 후보 수정·삭제 API는 두지 않는다.
  - (c) 복합 외래 키는 월드컵이 열려 있는지(`status = open`)를 보지 않는다. 닫힌 월드컵에 결과를 제출하면 거부(409)하는 것은 서비스가 한다.
  - (d) 후보 "정확히 8개"는 서비스가 상품 ID를 distinct로 만든 뒤 검사한다. 후보는 할당 복합 키라 `saveAll`이 같은 키를 merge로 흡수해 같은 상품을 두 번 담아도 오류 없이 1행만 남기 때문이다(`WorldCupPersistenceTests.saveAllAbsorbsDuplicateCandidateIntoOneRow`가 이 동작을 고정한다).
  - (e) 제목·설명 길이 CHECK는 `char_length`(코드 포인트 수)다. 서비스는 UTF-16 길이(`String.length()`)가 아니라 `codePointCount`로 1~30자·40자를 맞춘다.
- TC 시나리오 없음: ROC-286 — 월드컵 표 추가.
- 수정해야 할 문서(다른 사람 문서라 목록만): Confluence 데이터 스키마(3538955)에 월드컵 표 3개 추가([2026-10-29-confluence-spec-gaps.md](2026-10-29-confluence-spec-gaps.md)에 행을 더했다). `docs/db-schema.html`을 게시한 페이지 다시 게시.
- 후속 작업: ROC-287·288(API·서비스·랭킹 집계), ROC-299(상품이 내려갔을 때 월드컵 처리).

## 확인 필요
- 공통 ADR-070은 제안 상태다. 확정되면서 표·컬럼이 바뀌면 V13을 고치지 않고 새 버전 파일을 더한다.
- 상품이 내려가도(`product.status = hidden`) 후보 행과 이미 쌓인 우승 결과는 그대로 둔다. 내려간 상품이 든 진행 중 월드컵은 ROC-299가 상품을 내릴 때 닫는다(`2026-11-12-world-cup-auto-close.md`).
- 월드컵을 닫는 경로는 기업의 월드컵 내리기(ROC-287)와 상품 내림 때의 자동 닫기(ROC-299)다. 새 경로를 만들 때 `status`와 `closedAt`을 함께 바꿔야 한다(`worldCup_closedAt_check`).
- 소비자별 우승 결과를 읽는 API가 생기면 `worldCupResult ("consumerId")` 인덱스를 새 버전 파일로 더할지 정한다.
