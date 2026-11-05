# AI 인사이트 완료 결과 DB 저장과 같은 날(KST) 재사용: 표 `aiInsight`, 첫 완료 때 저장, 접수 시각 기준 날짜, 작업 조회 DB 대체

- 상태: 확정
- 날짜: 2026-11-05
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-203(이 작업), 공통 ADR-053([Confluence ADR 2026-11-05](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/11075586), 팀 합의 2026-11-05)·ADR-007(AI 결과는 DB에 저장하지 않음 → 인사이트 완료 결과만 예외)·ADR-013·014·018·043·048, 요구사항 FR-041·FR-042·NFR-009·AIR-010, ROC-62(FE 인사이트 연동), [2026-11-04-insight-jobs.md](2026-11-04-insight-jobs.md)(이 결정이 "끝난 작업이 있으면 새 작업" 부분을 대체), `2026-10-29-confluence-spec-gaps.md`

## 배경
인사이트는 요청할 때마다 AI 서버가 LLM을 새로 부른다(ADR-007, 2026-11-04-insight-jobs.md). 같은 상품·기간을 다시 열 때마다 비용이 들고, 월 예산 상한(NFR-009)에 닿으면 생성이 멈춘다. 메모리 보관소는 재시작·배포 때 사라지고 끝난 작업은 다시 쓰지 않는다. 공통 ADR-053은 인사이트 완료 결과만 DB에 저장하고 같은 기업·상품·기간은 같은 날(KST) 안에서 다시 쓰기로 정했다. 이 기록은 backend 구현 방식을 남긴다.

## 결정

### 1. 표 `aiInsight` (V10)
- 컬럼: `id` uuid PK, `companyId` FK company, `productId` FK product, `fromDate`·`toDate` date, `jobId` text UNIQUE, `traceId` text NULL, `result` jsonb, `requestedAt` timestamptz, `requestedDate` date, `completedAt` timestamptz. CHECK `fromDate <= toDate`.
- UNIQUE (`companyId`, `productId`, `fromDate`, `toDate`, `requestedDate`): 같은 날 같은 키는 한 행.
- 저장하지 않는 것: `FAILED` 작업, AI에 보낸 입력(`input`), 개인 단위 데이터(ADR-018, AIR-010).
- 지난 날짜 행은 지우지 않는다(ADR-053 미정 사항 "초안: 남김"을 따름).
- JPA 엔티티 없이 `JdbcTemplate`으로 쓴다(`insight/persistence/AiInsightRepository`). `insert ... on conflict do nothing`이라 같은 작업의 완료를 동시에 본 조회가 둘이어도 행은 하나다. 호출마다 자동 커밋이라 AI 호출·키 잠금 동안 DB 연결을 잡지 않는다.

### 2. 저장 시점: 작업이 `COMPLETED`가 된 것을 처음 본 갱신
- 갱신(`AiJobService.refresh`)은 작업 조회와 같은 키 재접수 때만 일어난다(스케줄러 없음). 인사이트용 후처리 `InsightResultHandler`(`AiJobProgressHandler`, type `insight`)가 갱신 뒤 `COMPLETED`면 저장한다.
- 저장에 필요한 상품·정규화한 기간은 메모리 보관소(`AiJobStore`)에 없어서 접수 때 `InsightJobTargets`(서버 메모리, jobId → 상품·기간)에 기억한다. 저장했거나 `FAILED`·삭제되면 지우고, 그 밖은 새 기록을 넣을 때 보관소 jobId 목록과 비교해 지운다(`IdeaAnalysisRecords`와 같은 방식).
- 기록이 없으면(접수 뒤 서버 재시작) 저장하지 않는다. 그 결과는 AI 서버에만 남고 다음 접수는 새로 만든다.
- 저장이 실패하면 `AiJobService`가 ERROR 로그(`AI job progress handler failed`)를 남기고 조회 응답은 그대로 준다. 결과는 메모리에서 계속 조회된다. 끝난 작업은 조회 때 다시 갱신하지 않으므로, 다시 저장하는 곳은 같은 키 재접수다(아래 3).
- AI가 `COMPLETED`인데 `result`가 없으면 저장하지 않고 WARN을 남긴다(`result`는 NOT NULL).

### 3. 접수 때 재사용
- 확인 순서: 403 `FORBIDDEN` → 404 `PRODUCT_NOT_FOUND` → 403 `FORBIDDEN_COMPANY` → 400 `INVALID_RANGE` → 422 `NO_DATA` → **같은 날 완료 결과 재사용** → 진행 중 중복 → AI 접수. 권한 확인과 NO_DATA는 재사용보다 먼저 끝난다.
- 키는 중복 방지 키와 같다: 기업 ID, 상품 ID, 정규화한 `from`·`to`. 같은 키로 **오늘(Asia/Seoul) 접수한** 행이 있으면 AI를 부르지 않고 202 `{ jobId, type: "insight", status: "COMPLETED", statusUrl }`(jobId는 저장된 값)이다. 로그는 진행 중 재사용과 같은 `AI_JOB_REUSED jobId=… type=insight status=COMPLETED requestId=…`.
- 재사용 조회는 키별 잠금 안에서 한다. DB에 행이 없으면 **메모리에 같은 키로 오늘 접수해 `COMPLETED`가 된 작업**(`AiJobStore.findLatestCompleted`)을 찾아, 저장을 다시 하고(실패해도 메모리 결과로) 그 작업을 준다. 조회 갱신은 메모리를 `COMPLETED`로 바꾼 뒤 키 잠금 밖에서 DB에 쓰므로, 그 사이에 들어온 재접수나 저장이 실패한 작업이 AI를 다시 부르지 않게 하려는 것이다(리뷰 지적). 진행 중 작업을 갱신했더니 방금 `COMPLETED`가 됐을 때도 같은 확인을 한 번 더 한다.
- 재사용용 DB 조회가 실패하면(`DataAccessException`) WARN을 남기고 재사용을 건너뛴 채 기존 경로(진행 중 중복 → AI 접수)로 간다. 재사용은 비용 절감이지 접수 조건이 아니다.
- **날짜는 접수 시각 기준이다.** AI 입력(집계)이 접수 때 계산되기 때문이다. 23:50 접수·00:10 완료 결과는 전날 결과라 00:10 재접수는 새로 만든다. `from`·`to`를 생략하면 `to`가 오늘로 채워지므로 다음 날에는 키부터 다르다.

### 4. 작업 조회 `GET /ai-jobs/{jobId}`: 메모리에 없으면 DB
- 보관소에 없으면(서버 재시작·보관 기간 24시간 지남·상한 정리) 종류별 후처리의 `findArchived(jobId)`로 찾는다. 지금은 인사이트만 구현한다. 찾은 작업은 `COMPLETED`이고 `createdAt` = 접수 시각, `attempts`는 없다.
- 소유 확인은 메모리 작업과 같다(다른 기업 403 `FORBIDDEN_COMPANY`, 결과 없음). 없으면 404 `JOB_NOT_FOUND`. AI 서버는 부르지 않는다.
- `AiJobService` 생성자는 바꾸지 않았다(`AiJobProgressHandler`에 기본 메서드 추가).

### 5. 메모리 보관은 그대로
진행 중 작업, 진행 중 중복 방지, 실패 알림, TTL·상한은 2026-11-04-insight-jobs.md 그대로다. DB는 완료 결과만 맡는다.

## 고려한 대안
- **JPA 엔티티**: `result`(jsonb)를 `JsonNode`로 매핑하려면 Hibernate JSON 매핑과 Jackson 3 조합을 확인해야 하고, `on conflict do nothing`은 어차피 네이티브 SQL이다. `JdbcBehaviorEventRecorder`처럼 JDBC로 썼다.
- **`StoredAiJob`에 상품·기간을 더하기**: 종류와 상관없는 보관소에 인사이트 전용 값이 들어가고, 이미 쓰는 생성자·테스트가 많다. 종류별 기록(`InsightJobTargets`)을 따로 두었다.
- **접수 때 행을 미리 만들고 완료 때 채우기**: 진행 중·실패 상태가 DB에 남아 ADR-053 "완료 결과만 저장"과 다르다.
- **완료 시각 기준 날짜**: 공통 ADR-053 검토 대안과 같은 이유로 고르지 않았다.

## 영향
- 바뀌는 것: `V10__ai_insight.sql`, `insight/persistence/AiInsight`·`AiInsightRepository`, `insight/service/InsightJobTargets`·`InsightResultHandler`, `InsightService`(재사용·대상 기억), `AiJobStore.findLatestCompleted`, `AiJobService.get`(DB 대체), `AiJobProgressHandler.findArchived`, `AiJobLog.reusedCompleted`, `docs/db-schema.html`, README, `CLAUDE.md`의 "AI 결과는 DB에 저장하지 않는다" 문장.
- 테스트: `InsightResultReuseApiTests`(저장·같은 날 재사용·조회 없이 끝난 작업·저장이 빠진 완료 작업의 메모리 재사용과 재저장·재시작 뒤 재사용과 조회·다른 기간·다른 기업·NO_DATA가 재사용보다 먼저·KST 자정·접수 시각 기준·TTL 뒤 조회·동시 조회), `SchemaMigrationTests`(표 17개·외래 키 27개·컬럼 148개). 기존 테스트 중 "COMPLETED 뒤 재접수는 새 작업"을 확인하던 두 개(`AiJobApiTests.submitAfterFinish`, `InsightSubmitApiTests.resubmitAfterUnpolledCompletionReusesResult`)를 새 규칙으로 바꾸고, 상한 테스트(`InsightJobCapacityApiTests`)는 지워진 작업이 404인지 보려고 `FAILED`로 끝내게 바꿨다(완료 결과는 DB에서 계속 조회되므로).
- TC 시나리오 없음: ROC-203 — 인사이트 완료 결과 저장, 같은 날(KST) 재사용, 메모리에 없는 작업의 DB 조회.
- 프론트(ROC-62): 접수 응답이 바로 `COMPLETED`일 수 있다. 폴링 없이 `statusUrl`을 한 번 조회하면 결과가 온다.
- 수정해야 할 문서(다른 사람 문서라 고치지 않고 목록만): 공통 ADR §1 목록(ADR-053 행, ADR-007·013·043·048 보완 표시)·§12, 데이터 스키마(표 16개 → 17개, `aiInsight`, "저장하지 않는 것"), 아키텍처 §7, 백엔드 API 명세서 §11(접수 응답이 `COMPLETED`일 수 있음, 재사용 규칙)·§12(메모리에 없으면 DB 조회).

## 확인 필요
- 지난 날짜 행 보관 기간(지금은 지우지 않음), 같은 날 강제 재생성 옵션(지금은 없음), 화면의 생성 시각 표시, `result` 크기 상한: 공통 ADR-053 미정 사항 그대로다.
- 서버 재시작 직후 완료된 작업(접수 기록이 사라짐)은 저장되지 않는다. 저장이 빠지면 그날 다음 접수가 AI를 한 번 더 부른다.
- `requestedDate`는 보관소의 `createdAt`(AI 접수 응답을 받은 뒤 보관한 시각)의 KST 날짜다. 집계는 그보다 조금(AI 접수 시간, 최대 8초) 앞서 계산되므로 KST 자정 직전 몇 초 안의 접수는 다음 날 결과로 저장될 수 있다. 영향이 작아 그대로 두었다.
- 서버가 둘 이상이면 접수 기록(`InsightJobTargets`)이 서버마다 따로라, 접수한 서버가 아닌 서버가 완료를 보면 저장하지 않는다(지금은 서버 1대 전제, 2026-11-04-insight-jobs.md와 같은 미정 사항).
