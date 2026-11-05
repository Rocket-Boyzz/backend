# 내일의 장

기업이 테스트 상품을 등록하면 가상 쇼핑몰에서 소비자의 조회·가상 구매 반응을 모아 수요 검증 대시보드와 AI 인사이트로 돌려주는 서비스.

- 개발 기간: 2026-10-26 ~ 11-20. Must 기능 우선.
- 저장소: `Rocket-Boyzz/frontend`(React·TypeScript), `backend`(Spring Boot), `ai`(FastAPI·LangGraph), `infra`, `qa`, `tomorrow-market`(공통 문서)
- Jira 프로젝트: `ROC`(내일의장)

## 작업 방식
- 팀 문서(Confluence·ADR) 내용이 필요하면 `docs-reader` 서브에이전트에 묻는다. 세션당 하나만 만들고, 이후에는 같은 docs-reader를 이어서 부른다.
- 코드 구현은 `implementer` 서브에이전트에 맡긴다. 작업을 넘길 때 Jira 키, 대상 저장소, 완료 기준, docs-reader에게 받은 내용 중 그 작업에 필요한 부분을 함께 준다.
- 구현이 끝나면 `reviewer` 서브에이전트로 검토한다.
- 메인 에이전트는 작업을 나누고, 결과를 모아 사용자에게 보고한다.
- Jira 키가 없는 작업은 Git 작업 전에 사용자에게 키를 확인한다.
- 작업 중 설계·정책·범위에 대한 결정이 나오면 `adr` 스킬로 기록할지 사용자에게 묻는다.

## 팀 지침 (스킬)
| 스킬 | 언제 |
|---|---|
| `git-convention` | 브랜치·커밋 작성 |
| `code-convention` | 코드 작성·수정 |
| `jira-workflow` | Jira Task 등록·상태 관리, 에픽 선택 |
| `api-convention` | API 설계·구현·연동 |
| `ai-agent-rules` | AI 서버·에이전트·프롬프트 작업 |
| `adr` | 결정을 기록하거나, 이미 정해진 결정이 있는지 찾을 때 |
| `bdd-test` | 기능 구현·테스트 작성(.feature에서 시작하는 TDD), 테스트 규칙 점검(`/bdd-test check`) |

---

# 이 저장소: backend

- 역할: 브라우저용 API(`/api/v1`), 인증·권한, 지표 집계, AI 서버 호출과 작업 결과 전달
- 스택: Spring Boot 4, Java 21, Gradle, PostgreSQL

## 명령어
- 빌드: `./gradlew build`
- 실행: `./gradlew bootRun`
- 테스트: `./gradlew test` (`@todo` 시나리오만: `./gradlew test -Dcucumber.filter.tags="@todo"`, 한 TC만: `-Dcucumber.filter.tags="@TC-EVT-001"`)
- 포매팅: 포매터(spotless)는 아직 설정되지 않았다. 설정되면 여기에 적는다.

## 이 저장소에서 지킬 것
- 사용자 식별은 항상 JWT 토큰으로 한다. URL의 ID가 아니라 토큰의 계정 ID와 역할로 소유 여부를 확인한다.
- 전환율, 소표본 여부, 가격 참고 통계는 서버가 계산한다. AI 서버에 계산을 맡기지 않는다.
- AI 서버를 부르기 전에 권한(자사 상품인지 등)을 확인하고, `X-Request-Id` 헤더로 `requestId`를 넘긴다.
- AI 결과는 DB에 저장하지 않는다. 예외는 AI 인사이트 완료 결과 하나로, `aiInsight`에 저장해 같은 기업·상품·기간을 같은 날(KST) 안에서 다시 쓴다(공통 ADR-053). AI 작업 상태·결과는 backend 서버 메모리에 보관 기간(TTL)을 두고 임시로 둔다. Redis는 쓰지 않는다(공통 ADR-043).
- 최초 포함 3번 모두 실패한 AI 작업은 운영자 알림을 남긴다(개인 단위 데이터 제외).
- 행동 이벤트는 추가만 하고 고치지 않는다. 이벤트 `id`로 중복을 막고, 기업·운영자 계정의 행동은 기록하지 않는다.
- 가상 주문·진열 요청은 `Idempotency-Key`로 중복을 막는다.
- DB 스키마를 바꾸면 마이그레이션과 관련 명세를 함께 수정한다.
- 대시보드 지표 API는 3초 안에 응답해야 한다.
