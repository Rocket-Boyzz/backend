# 월드컵은 기업만 만든다: V15로 주최자 종류 컬럼을 없애고 companyId를 필수로, 운영진 월드컵 행이 있으면 지우지 않고 중단

- 상태: 확정
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-316(이 작업), ROC-286(월드컵 표, 최신 본문), 저장소 ADR [2026-11-12-world-cup-schema.md](2026-11-12-world-cup-schema.md)(결정 1의 주최자 종류 부분을 이 ADR이 대체), [2026-11-06-category-naver-code-constraint.md](2026-11-06-category-naver-code-constraint.md)(기존 데이터가 있으면 고치지 않고 실패하는 V11 선례), 공통 ADR-070(2026-11-12, 제안)

## 배경
- ROC-286의 최신 Jira 본문은 `worldCup`을 `id, companyId(필수 FK → company), title, description?, status('open','closed'), createdAt, closedAt?`로 정했다. 월드컵은 기업만 만들고 주최자 종류는 없다.
- 그런데 V13(이미 develop·dev DB에 적용)은 운영자 월드컵과 기업 월드컵이 한 표를 쓰게 `"organizerType"`('operator','company') 컬럼, NULL을 허용하는 `"companyId"`, 둘의 짝 CHECK(`worldCup_companyId_check`)를 넣었다. 운영자 월드컵을 만드는 경로는 코드에 없다(등록 API는 기업 월드컵 하나뿐이다).
- 적용된 V13은 고칠 수 없으므로 표를 최신 본문에 맞추는 새 마이그레이션이 필요하다.

## 결정
1. **V15** `V15__world_cup_company_only.sql`로 맞춘다. V13은 고치지 않는다.
   - `"worldCup_companyId_check"`(주최자 종류와 기업 짝)를 지우고 `"organizerType"` 컬럼을 지운다(컬럼 CHECK `worldCup_organizerType_check`는 컬럼과 함께 사라진다). `"companyId"`는 NOT NULL로 한다.
   - 그대로 두는 것: 외래 키 `worldCup_companyId_fkey`, 상태·닫은 시각 짝 CHECK `worldCup_closedAt_check`, 제목·설명·상태 CHECK, 인덱스 2개(소비자 목록용, 기업 목록용).
   - 표·컬럼 설명(`comment on`)을 "월드컵은 기업만 만든다"로 고친다.
2. **운영진 월드컵 행(`"companyId" is null`)이 있으면 고치거나 지우지 않고 중단한다.** `DO` 블록이 그 수를 세어 `V15: ... (operatorWorldCups=N)` 오류로 실패하고, Flyway가 마이그레이션을 트랜잭션 안에서 실행하므로 DB는 V14 그대로 남는다(V11과 같은 방식). 운영진 월드컵이 하나도 없으면 그대로 적용된다.
   - 지우지 않는 까닭: 운영진 월드컵이 있다면 후보(`worldCupCandidate`)와 우승 결과(`worldCupResult`, 복합 외래 키)가 매달려 있을 수 있다. 자동으로 지우려면 결과 → 후보 → 월드컵 순으로 지워야 하고, 소비자가 남긴 결과(되돌릴 수 없는 행)와 랭킹 값이 사라진다.
   - 기업에 붙이지 않는 까닭: 어느 기업의 월드컵인지 알 수 없다. 임의 기업에 붙이면 그 기업의 목록·랭킹에 남의 월드컵이 생긴다.
   - 운영 절차: 중단되면 `select id, title, status, "createdAt" from "worldCup" where "companyId" is null;`로 찾아 사람이 확인한 뒤(결과 → 후보 → 월드컵 순) 지우고 다시 기동한다. 지금은 만드는 경로가 없어 dev에도 없을 것으로 본다(dev DB를 직접 확인하지는 않았다. 아래 "확인 필요").
3. **코드**: `WorldCup`에서 `organizerType` 필드·`getOrganizerType()`·`ORGANIZER_OPERATOR`·`ORGANIZER_COMPANY`·`byOperator()`를 지운다. 남은 팩토리 `byCompany(title, description, companyId)`는 `companyId`가 `null`이면 `NullPointerException`이고, 매핑은 `nullable = false, updatable = false`다.
   - 등록 서비스는 `WorldCup.byCompany`만 불렀고, 목록·내리기·랭킹·소비자·자동 닫기 쿼리는 이 컬럼을 읽거나 쓰지 않았다. 그래서 코드 변경은 엔티티와 "운영자 월드컵" 주석 정리뿐이다.
   - 소유 확인은 그대로 `Ownership.requireOwnedBy`다. `Owner.companyId()`는 이제 항상 값이 있어(NOT NULL) "운영자 월드컵이면 거부" 분기는 원래 따로 없었고 주석만 정리했다. 다른 기업의 월드컵은 403 `FORBIDDEN_COMPANY`다.
   - 자동 닫기는 주최 기업과 상관없이 그 상품이 든 진행 중 월드컵을 모두 닫는다(ROC-299, 그대로).
   - API 요청·응답 모양과 오류 코드는 바뀌지 않는다(응답에는 원래 주최자 종류가 없었다).
4. **테스트**
   - 삭제(다른 기업 월드컵 테스트와 의미가 같아 대체 없음): `CompanyWorldCupManageApiTests.closeOperatorWorldCup`(기업이 운영자 월드컵을 내리면 403 → 이미 `closeOtherCompanysWorldCup`이 다른 기업 월드컵 403을 확인), `WorldCupRankingApiTests.operatorWorldCupIsForbiddenForCompany`(다른 기업 월드컵 랭킹 403은 `다른 기업의 월드컵은 403 FORBIDDEN_COMPANY` 테스트가 확인), `WorldCupRankingApiTests.consumerCanSeeOperatorWorldCup`(소비자가 후보 8개 랭킹을 본다 → 기업 월드컵 랭킹 테스트들이 같은 확인을 한다).
   - 기업 월드컵으로 대체: `listsOnlyOwnWorldCups`(운영자 월드컵 제외 조건 삭제), 소비자 목록 `listsOnlyOpenWorldCups`·`listHasNoOrganizerOrCompanyInfo`(운영자 월드컵 대신 다른 기업 월드컵), 자동 닫기 `closesWorldCupsOfOtherCompanies`·`closesAllCompaniesWorldCupsForSharedExistingProduct`(운영자 월드컵 대신 세 번째 기업 월드컵), 영속성 테스트(운영자 월드컵 저장 → 기업 월드컵 저장).
   - 바꾼 것: `WorldCupMigrationTests`의 주최자 종류·기업 짝 CHECK 테스트를 "companyId NOT NULL·외래 키" 테스트(`requiresCompanyId`)로, V15 적용·컬럼 없음·CHECK 목록 확인 테스트 추가. `SchemaMigrationTests`의 컬럼 수는 166개 → 165개.
   - 새로 쓴 것: `WorldCupCompanyOnlyMigrationTests`가 별도 스키마에 V14까지 적용하고 V14 모양 행을 넣어 V15를 확인한다(운영진 월드컵 없음·빈 표는 적용, 운영진 월드컵 있으면 수를 알리며 실패하고 아무것도 바뀌지 않음, 정리한 뒤 다시 적용). `WorldCup.byCompany(…, null)`은 `NullPointerException`임을 영속성 테스트가 확인한다.
5. **컬럼 순서**: Jira 본문은 `companyId`를 `id` 다음에 적었지만 V13의 물리적 순서는 `id, title, description, (organizerType), companyId, ...`다. PostgreSQL은 컬럼 순서를 바꾸려면 표를 다시 만들어야 하고 순서는 동작에 영향이 없어 바꾸지 않았다.

## 고려한 대안
- **운영진 월드컵 행을 지우는 마이그레이션**: 후보·우승 결과까지 함께 지워야 하고 소비자 결과가 사라진다. 없을 것으로 보는 행 때문에 되돌릴 수 없는 삭제를 자동으로 하지 않는다.
- **운영진 월드컵을 임의 기업에 붙이기**: 어느 기업의 월드컵인지 알 수 없어 그 기업의 목록·랭킹에 남의 월드컵이 생긴다.
- **V13을 고쳐 처음부터 기업 전용으로**: V13은 develop·dev DB에 적용됐다. 적용된 마이그레이션의 내용을 바꾸면 Flyway 체크섬 검증이 실패한다.
- **`organizerType`을 남기고 항상 'company'로 두기**: 최신 본문에 없는 컬럼이고 값이 하나뿐이라 의미가 없다. 운영자 월드컵 경로가 다시 생기면 그때 새 버전 파일로 정한다.

## 영향
- 바뀌는 것: V15, `worldcup` 패키지의 `WorldCup` 엔티티와 주석, 테스트(위 4), README의 DB 스키마 절·migration 목록, `docs/db-schema.html`, 기존 월드컵 ADR 5개의 문구.
- 컬럼 166개 → 165개, 표 20개·외래 키 32개는 그대로다.
- 배포: V15 뒤에는 옛(V13~V14) 코드가 재기동하지 못한다. 옛 `WorldCup` 엔티티가 `organizerType`을 매핑하고 `ddl-auto=validate`가 기동 때 컬럼이 없다고 막는다. 이미 떠 있는 옛 인스턴스는 월드컵 등록 insert만 실패하고 목록·내리기·랭킹·소비자 쿼리는 그 컬럼을 읽지 않아 계속 동작한다. **배포 순서는 옛 인스턴스를 먼저 내리고 새 인스턴스를 올린다.**
- 롤백: V15는 되돌릴 수 없다(지운 컬럼과 값은 복구되지 않는다). 앱만 이전 버전으로 롤백하면 컬럼이 없어 기동하지 못한다. 롤백은 V16으로 주최자 종류 컬럼을 다시 더하거나 DB를 복구해서 한다.
- 잠금: V15는 검사와 변경을 같은 잠금 안에서 하려고 `"worldCup"`을 `ACCESS EXCLUSIVE`로 먼저 잠근다(`lock_timeout` 5초). 검사 뒤 변경 전에 운영진 월드컵 행이 끼어들 수 없다.
- 수정해야 할 문서(다른 사람 문서라 목록만): Confluence 데이터 스키마(3538955)의 월드컵 표에서 `organizerType` 제외·`companyId` 필수 표시([2026-10-29-confluence-spec-gaps.md](2026-10-29-confluence-spec-gaps.md)의 월드컵 표 행을 고쳤다). 공통 ADR-070(제안)이 `organizerType`을 두었다면 최신 본문에 맞춰 고친다. `docs/db-schema.html`을 게시한 페이지 다시 게시.
- TC 시나리오 없음: ROC-316 — 월드컵 표 정리. 위 4의 테스트는 .feature가 아직 없는 동안의 단위 테스트다.

## 확인 필요
- dev DB에 `"companyId" is null`인 월드컵이 정말 없는지: 배포 전에 위 찾기 쿼리로 한 번 확인한다. 있으면 V15가 중단되고 서버가 뜨지 않는다.
- ROC-316 이후 운영자 월드컵은 없다(ROC-298은 취소됨). 운영자가 월드컵을 만드는 경로가 다시 필요해지면 새 버전 파일로 주최자 구분을 다시 정한다.
