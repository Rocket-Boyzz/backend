# AI 인사이트 접수·작업 조회 API와 서버 메모리 작업 보관: 조회할 때만 갱신, TTL 24시간·최대 2,000건, 실패는 구조화 로그 알림

- 상태: 일부 대체됨(→ [2026-11-04-insight-input.md](2026-11-04-insight-input.md): AI에 보내는 본문에 `input`을 더함, NO_DATA 판단을 대시보드 계산 결과로 바꿈. → [2026-11-05-insight-result-reuse.md](2026-11-05-insight-result-reuse.md): 인사이트 완료 결과를 DB에 저장하고 같은 날 재사용, 메모리에 없는 작업은 DB에서 조회(공통 ADR-053). → [2026-11-09-insight-failure-codes.md](2026-11-09-insight-failure-codes.md): 실패한 인사이트의 작업 조회 응답 `error`를 AI 오류 그대로가 아니라 사용자용 코드·고정 문구로 바꾸고, 실패 원인 로그 `AI_JOB_FAILURE_DETAIL`을 더함(ROC-213). 나머지는 그대로 확정). 보관 기간·상한 값, 알림 채널, 결과 필드(ADR-037)는 미정, 아래 「확인 필요」
- 날짜: 2026-11-04
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-186(이 작업), ROC-185(AI 서버 호출 클라이언트, `2026-11-04-ai-server-client.md`)·ROC-187(AI 입력용 집계 변환, 당시 push/pull 미정 → push로 확정, 2026-11-04-insight-input.md), Confluence 백엔드 API 명세서 §11·§12(3440715, 초안) · 공통 ADR-007(AI 결과는 DB에 저장하지 않음)·ADR-013(202 + 작업 조회)·ADR-014(재시도는 AI 서버, 3번 모두 실패하면 운영자 알림)·ADR-016·ADR-039(소표본은 거절하지 않음)·ADR-037(결과 필드 제안)·ADR-040(제안: 접수 거절 403·422·503, 인사이트는 주 단위)·ADR-043(제안: 서버 메모리 TTL 보관, Redis 없음)·ADR-045(AI 오류 변환), ai 저장소 develop(a2e71cc) `app/main.py`·`app/jobs.py`, frontend develop `src/pages/insights/insightTypes.ts`·`useInsightJob.ts`, `2026-10-29-confluence-spec-gaps.md`

## 배경
기업은 대시보드에서 상품·기간을 골라 AI 인사이트를 요청한다. AI는 오래 걸리므로 접수는 202 + `jobId`로 바로 끝내고 결과는 작업 조회로 받는다(ADR-013). ROC-185가 AI를 부르는 클라이언트(`AiServerClient`)를 만들었고, 이 작업(ROC-186)은 그 위에 브라우저용 API 둘과 작업 상태를 두는 곳을 만든다.

- 접수 `POST /company/products/{productId}/insights`(§11): 요청 `{ from, to }` → 202 `{ jobId, type: "insight", status: "CREATED", statusUrl }`. 거절은 403 `FORBIDDEN_COMPANY`·422 `NO_DATA`("아직 수집된 반응이 없습니다.")·503 `AI_BUDGET_EXCEEDED`(AI가 접수 응답으로 줌).
- 작업 조회 `GET /ai-jobs/{jobId}`(§12): 작업을 만든 기업만. 200 `{ jobId, type, status, traceId, createdAt?, result?, error? }`, 다른 기업 403 `FORBIDDEN_COMPANY`, 없거나 보관 기간이 지났으면 404 `JOB_NOT_FOUND`.
- 공통 ADR-043(제안): AI 작업 상태·결과는 backend 서버 메모리에 TTL을 두고 보관한다(DB·Redis 없음). 같은 기업·상품·기간의 `CREATED`·`RUNNING` 작업이 있으면 새로 만들지 않고 같은 `jobId`를 202로 준다. 끝난 작업이 있으면 새 작업을 만든다.
- ai develop(a2e71cc): `POST /ai/v1/insights` 본문 `{ productId, from, to, unit }`(camelCase) → 202 `{ jobId, type, status }`, `GET /ai/v1/jobs/{id}` → `{ jobId, type, status, traceId, result?, error? }`. ai 작업은 TTL 없이 남는다. ai PR #67의 입력 본문(`input`, push 방식)은 ROC-187 범위라 이 작업은 보내지 않았다(ROC-187에서 더함).

## 결정

### 사용자 결정 (2026-11-04, 문주현)
1. **갱신은 조회할 때만 한다.** 브라우저가 `GET /ai-jobs/{id}`를 부르면, 저장된 작업이 `CREATED`·`RUNNING`일 때만 `AiServerClient.getJob`으로 AI를 조회해 메모리를 갱신하고 돌려준다. `COMPLETED`·`FAILED`는 AI를 다시 부르지 않고 메모리 값을 준다. 스케줄러·백그라운드 스레드는 없다.
2. **보관 기간 24시간, 최대 2,000건**(`rocket.ai.jobs.ttl=24h`, `rocket.ai.jobs.max-entries=2000`). ADR-043이 미정이라 임시값이다. 상한을 넘으면 가장 오래된 **끝난** 작업부터 지우고, 진행 중 작업만으로 꽉 차면 새 접수를 거절한다. 서버 재시작 때 작업이 사라지는 것은 받아들인다.
3. **운영자 알림은 구조화 로그 한 줄이다.** 작업이 `FAILED`가 된 것을 처음 본 순간 작업당 한 번 ERROR 로그를 남긴다: `jobId·traceId·type·code·attempts·occurredAt·requestId`. 기업 ID·상품 ID·소비자 ID·지표 값은 넣지 않는다(AIR-016). 대상은 AI가 준 `FAILED` 전부다. 채널(Slack 등)이 정해지면 바꿀 수 있게 한 지점(`AiJobFailureNotifier` 인터페이스 + 로그 구현)에 둔다.
4. **AI의 400 `INVALID_INPUT`은 인사이트 접수에서 500 `INTERNAL_ERROR`로 바꾼다.** backend가 AI에 보낸 요청이 잘못된 것(backend 버그)이지 사용자가 고칠 입력이 아니다. AI가 보낸 원문(`message`·`details`)은 ERROR 로그에만 남기고 화면에는 AI 내부 필드명을 노출하지 않는다. `AiServerClient`는 바꾸지 않고 인사이트 접수 쪽에서 처리한다.

### 1. 위치와 구성
| 클래스 | 역할 |
|---|---|
| `insight/controller/InsightController` | `POST /api/v1/company/products/{productId}/insights`(202) |
| `insight/service/InsightService` | 확인 순서, 기간 정규화, NO_DATA 판단, 중복 방지, AI 접수, 보관 |
| `insight/dto/InsightAcceptedResponse` | 접수 응답 `{ jobId, type, status, statusUrl }` |
| `ai/job/controller/AiJobController` | `GET /api/v1/ai-jobs/{jobId}` |
| `ai/job/service/AiJobService` | 소유 확인, 진행 중 작업만 AI에 물어 갱신, 실패 알림 호출 |
| `ai/job/store/AiJobStore`·`StoredAiJob`·`AiJobProperties` | 서버 메모리 보관소(TTL·상한·갱신 규칙), 읽은 시점의 사본, `rocket.ai.jobs.*` 설정 |
| `ai/job/service/AiJobFailureNotifier`·`LoggingAiJobFailureNotifier`·`AiJobFailure` | 운영자 알림 지점과 로그 구현 |
| `ai/job/dto/AiJobResponse` | 작업 조회 응답 |
| `dashboard/service/RequestedPeriod` | 대시보드에서 꺼낸 `from`·`to` 해석 규칙(동작 변화 없음, 별도 refactor 커밋) |

작업 보관소·알림은 인사이트 전용이 아니다(1차 분석·소개문 초안 같은 다른 AI 작업도 같은 보관소를 쓸 수 있게 `ai/job`에 두었다). 인사이트에만 있는 것(중복 방지 키·기간·NO_DATA)은 `insight`에 둔다.

### 2. 접수 `POST /company/products/{productId}/insights`
- **확인 순서(대시보드와 같다)**: 기업 아님 403 `FORBIDDEN`(경로 규칙) → 상품 없음 404 `PRODUCT_NOT_FOUND` → 다른 기업 상품·기업과 연결되지 않은 기존 상품 403 `FORBIDDEN_COMPANY` → 기간 형식·순서 400 `INVALID_RANGE` → 고른 기간에 고유 조회자 0명 422 `NO_DATA` → 중복 확인 → AI 접수. 소유 확인은 토큰의 기업 ID와 `product.companyId`로 하고 AI를 부르기 전에 끝낸다. 상품 상태로 막지 않는다(내린 상품도 소유 기업은 접수할 수 있다).
- **요청 본문**: `{ from?, to? }`(둘 다 선택). 대시보드의 쿼리 `from`·`to`와 같은 규칙(`RequestedPeriod`)이다: 앞뒤 공백을 지운 `YYYY-MM-DD`만 받고, 생략하면 운영 기간(진열일 ~ 오늘, 내린 상품은 내린 날)으로 채우며, 시작일이 종료일보다 늦으면 400 `INVALID_RANGE`(`details.fields`). 본문을 JSON 값 그대로 받아 소유 확인 뒤에 검사한다(남의 상품에는 본문과 관계없이 403, 자사 상품 내리기 API와 같은 방식). 본문이 없으면 둘 다 생략이고, JSON이 아니면 400 `INVALID_INPUT`, JSON이 객체가 아니면 400 `INVALID_INPUT`, `from`·`to`가 문자열이 아니면(예: 숫자) 형식이 틀린 값이라 400 `INVALID_RANGE`다.
- **AI에 보내는 본문**: `{ productId, from, to, unit: "week", input }`(`input`은 ROC-187이 더했다 → [2026-11-04-insight-input.md](2026-11-04-insight-input.md)). 인사이트는 항상 주 단위다(ADR-040). `from`·`to`는 정규화한 요청 기간 그대로(운영 기간과 교집합을 내지 않는다)이고, 기업·소비자 ID·상품명은 보내지 않는다. `X-Request-Id`는 요청의 requestId다(요청 스레드에서 꺼내 인자로 넘긴다).
- **NO_DATA**(ROC-187부터 `ProductMetricsQuery.countCore`를 직접 부르지 않고 대시보드 계산 결과의 `core.uniqueViewers`로 판단한다. 결과는 같다): 같은 기간 대시보드 계산의 **고유 조회자**가 0명이면 422다(운영 기간과 겹치는 부분만 센다. 겹치는 날이 없어도 0명). 구매만 있고 조회가 없는 기간도 고유 조회자 0명이라 NO_DATA다(대시보드의 "데이터 없음"(조회·구매 0건)보다 좁다. ADR-040 3장이 고유 조회자 0명이라고 적었다). **소표본은 거절하지 않는다**(ADR-039).
- **중복 방지**: 키는 (기업 ID, 상품 ID, 정규화한 `from`, `to`)다. 같은 키의 `CREATED`·`RUNNING` 작업이 보관소에 있으면 **돌려주기 전에 AI에 한 번 물어 갱신한다**(작업 조회와 같은 갱신 함수 `AiJobService.refresh`를 재사용하므로 `FAILED` 알림은 작업당 한 번이다). 조회하는 사람이 없으면 AI가 끝낸 작업도 메모리에서는 진행 중으로 남기 때문이다.
  - 갱신 뒤에도 진행 중이면 AI 접수를 부르지 않고 그 작업의 `jobId`를 202로 준다(응답의 `status`는 갱신한 상태).
  - 갱신 뒤 끝났으면(`COMPLETED`·`FAILED`) 중복으로 보지 않고 새 작업을 만든다. 끝난 작업은 그대로 보관돼 이전 `jobId`로 결과를 조회할 수 있다. `FAILED`면 이 갱신이 운영자 알림 로그를 한 번 남긴다.
  - AI가 작업을 모른다(404 `JOB_NOT_FOUND`)고 하면 보관소에서도 지우고 새 작업을 만든다.
  - **AI 조회가 그 밖의 이유로 실패(503·504·연결 실패 등)하면 오류를 전달하지 않고 보관된 작업을 그대로 돌려준다**(WARN 로그). 이유: 그 작업은 여전히 유효할 수 있고, 갱신 실패는 접수 요청이 잘못된 것이 아니다. 오류를 전달하면 사용자는 AI가 불안정할 때 이미 있는 작업으로 돌아가지도 못한다. 새로 접수하려 해도 같은 AI를 불러야 해 어차피 불안정하다. 다음 작업 조회(폴링)가 다시 갱신한다. 대안은 오류 전달(사용자가 AI 상태를 바로 알지만 같은 jobId로 돌아갈 수 없음)이었다.
  - 끝난 작업이나 보관 기간이 지난 작업은 처음부터 중복으로 보지 않는다.
  - **잠금은 키별이다.** 같은 키의 접수만 서로 기다리고, "중복 확인 → AI 조회 → 자리 확인 → AI 접수 → 보관"이 한 잠금 안이라 동시에 와도 AI 접수는 한 번만 부른다(동시 6요청을 `CountDownLatch`로 동시에 시작하는 테스트). 다른 키의 접수는 느린 AI(최대 연결 3초 + 응답 5초)를 기다리지 않는다(한쪽 AI 접수를 2초 지연시켜도 다른 키 접수가 바로 끝나는 테스트). 잠금은 `ConcurrentHashMap<키, 잠금>`에 두고 그 키를 쓰는(기다리는 중 포함) 접수 수를 세어, 0이 되면 맵에서 지운다(쌓이지 않는다).
- **jobId**: AI 서버가 준 `jobId`를 그대로 쓴다(ADR-043 "같은 jobId", `statusUrl` = `/api/v1/ai-jobs/{jobId}`). 경로에 쓸 수 없는 값(`[A-Za-z0-9_-]{1,64}`이 아님)이면 작업 조회 때 AI를 부를 수 없어 보관하지 않고 503 `AI_UNAVAILABLE`로 처리한다(`AiServerClient.getJob`이 받는 모양과 같은 검사를 접수 때 한 번 더 한다). **이미 보관 중인 `jobId`(진행 중·끝난 작업 모두)와 같은 값을 AI가 주면 덮어쓰지 않고**(다른 기업의 작업이 바뀔 수 있다) 보관하지 않은 채 503 `AI_UNAVAILABLE`(WARN 로그)로 거절한다(`AiJobStore.add`가 빈 값을 돌려준다).
- **AI 오류**: `AiServerClient`가 던진 예외를 그대로 전달한다(공통 오류 형식 4xx·5xx는 상태·code·message·details 그대로, 연결 실패·형식 이상 503 `AI_UNAVAILABLE`, 시간 초과 504 `AI_TIMEOUT`). 503 `AI_BUDGET_EXCEEDED`도 이 경로다. 예외는 400 `INVALID_INPUT` 하나로, 위 사용자 결정 4대로 500 `INTERNAL_ERROR`로 바꾸고(응답에는 AI 원문 없음) ERROR 로그에 AI의 `message`·`details`를 남긴다. **접수가 실패하면 보관소에 아무것도 남기지 않는다.**
- DB 연결을 AI 호출 동안 잡지 않는다(트랜잭션 없음. 상품 조회·지표 조회는 각각 짧게 끝난다).

### 3. 작업 조회 `GET /ai-jobs/{jobId}`
- **확인 순서**: 기업 아님 403 `FORBIDDEN`(경로 규칙) → 보관소에 없음(없거나 보관 기간이 지남) 404 `JOB_NOT_FOUND` → 작업을 만든 기업이 아님 403 `FORBIDDEN_COMPANY`(저장된 작업의 기업 ID와 토큰의 계정 ID 비교, 결과·상태 없음). 형식이 이상한 `jobId`도 보관소에 없으므로 AI에 가지 않고 404다.
- **갱신**: 저장된 작업이 `CREATED`·`RUNNING`이면 `AiServerClient.getJob(jobId, requestId)`로 AI에 물어 상태·`traceId`·`attempts`(AI가 주면)를 갱신한다. `COMPLETED`면 `result`(AI가 준 JSON 그대로), `FAILED`면 `error`(`code`·`message`·`details`, `AiErrorLimits` 제한 적용)를 보관한다. 끝난 작업은 다시 바뀌지 않고 AI를 부르지 않는다. AI가 나중에 `traceId`·`attempts`를 빼도 알던 값을 지우지 않는다.
- **AI 조회 실패**: 연결·시간 초과·오류 응답이면 그 오류를 그대로 전달하고(503 `AI_UNAVAILABLE` 등) 작업은 바꾸지 않는다. 다음 폴링(2초)이 다시 시도한다.
- **AI가 작업을 모른다(404 `JOB_NOT_FOUND`)**: 메모리 작업을 `FAILED`로 만들지 않고, 메모리에서도 지운 뒤 같은 404 `JOB_NOT_FOUND`를 준다(backend 코드와 같은 code). 지우지 않으면 AI에서 사라진 작업이 진행 중으로 남아, 같은 기업·상품·기간의 다시 접수가 계속 이 죽은 작업으로 돌아간다(서버 재시작으로 AI가 작업을 잃은 경우 등).
- **응답**: `{ jobId, type, status, traceId, createdAt, result, error }`. (ROC-213: 실패한 인사이트의 `error`는 AI가 준 값 그대로가 아니라 사용자용 `{ code: NO_DATA | INSIGHT_FAILED, message, details }`다 → [2026-11-09-insight-failure-codes.md](2026-11-09-insight-failure-codes.md). 아래 보관소에는 AI의 원래 오류를 그대로 둔다.) 값이 없는 필드(`traceId`가 아직 없음, 끝나지 않은 작업의 `result`, 실패하지 않은 작업의 `error`)는 `null`이 아니라 키를 뺀다(프론트 `InsightJob`의 선택 필드 `traceId?`·`result?`·`error?`와 맞춤). `createdAt`은 접수 시각(ISO 8601 UTC)이다. 기업 ID·상품 ID는 싣지 않는다.

### 4. 서버 메모리 보관 (`AiJobStore`)
- 설정(`application.properties`): `rocket.ai.jobs.ttl=24h`, `rocket.ai.jobs.max-entries=2000`. 0 이하·1 미만이면 기동하지 않는다. **둘 다 팀 합의 전 임시값**이다(ADR-043 미정).
- **보관 기간은 접수 시각 기준이다.** `now >= createdAt + ttl`이면 없는 것으로 본다(24시간 직전까지는 있고 24시간이 되면 404). 지운 것은 다음 호출 때 모아 지우므로(스케줄러 없음) 만료된 작업은 어떤 메서드로도 보이지 않는다. 상태가 바뀌어도 기간이 늘어나지 않는다.
- **상한**: 접수 전에 "상한 미만이거나 지울 수 있는 끝난 작업이 있는지"(`hasRoom`)를 확인하고, 보관할 때 상한 이상이면 접수가 가장 오래된 끝난 작업부터 지운다. 진행 중 작업은 지우지 않는다. 진행 중 작업만으로 꽉 차면 AI를 부르기 전에 503 **`AI_UNAVAILABLE`**(메시지 "AI 요청이 많아 지금은 접수할 수 없습니다. 잠시 후 다시 시도해 주세요.")로 거절한다. 확인과 보관 사이에 다른 접수가 끼면 상한을 진행 중 접수 수만큼 잠깐 넘을 수 있고, 끝난 작업이 생기면 다음 접수 때 줄어든다.
- 하나의 잠금 아래에서 메모리만 만지고 I/O는 하지 않는다. AI 호출은 보관소 밖에서 한다.
- 서버를 재시작하면 모든 작업이 사라지고(작업 조회 404 `JOB_NOT_FOUND`), 서버가 둘 이상이면 서버마다 따로다(미정, 아래).

### 5. 운영자 알림 (`AiJobFailureNotifier`)
- 보관소가 진행 중 작업을 `FAILED`로 바꾼 호출만 알린다. 진행 중 → `FAILED`는 작업당 한 번뿐이라 같은 작업의 동시 조회·반복 조회에도 한 번이다(동시 4조회 테스트).
- 로그: ERROR `LoggingAiJobFailureNotifier`, `AI_JOB_FAILED jobId=… traceId=… type=insight code=… attempts=… occurredAt=… requestId=…`. `traceId`는 작업 값, 없으면 `error.details.traceId`, `attempts`는 AI가 준 값, 없으면 `error.details.attempts`, `code`는 `error.code`다. 모르는 값은 `null`로 남긴다. `occurredAt`은 backend가 처음 확인한 시각, `requestId`는 그 조회 요청의 값이다. 기업·상품·소비자 ID, 지표 값, AI가 쓴 `message`·`result`는 넣지 않는다(실패 원인의 사유 종류는 별도 줄 `AI_JOB_FAILURE_DETAIL`, ROC-213)(테스트가 기업 ID·상품 ID·상품명·메시지가 없음을 확인).
- 알림 구현이 예외를 던져도 작업 조회 응답은 준다(이미 `FAILED`로 바뀌어 다시 알리지 않으므로 ERROR 로그 한 줄을 남김).
- ADR-014의 "최초 포함 3번 모두 실패" 조건은 이 구현이 따로 확인하지 않는다. AI가 `FAILED`로 돌려주면 모두 알린다(사용자 결정 3).
- 알림 대상 밖: 접수 응답에서 이미 `FAILED`인 상태가 오는 경우(AI가 접수 응답으로 주지 않는 값이라 처리하지 않음).

### 6. 오류 코드 추가
| code | HTTP | 쓰임 |
|---|---|---|
| `NO_DATA` | 422 | 접수: 고른 기간 고유 조회자 0명. 메시지 "아직 수집된 반응이 없습니다."(명세 §11) |
| `JOB_NOT_FOUND` | 404 | 작업 조회: 보관소에 없음. 메시지 "작업이 없거나 보관 기간이 지났습니다." AI가 보내는 같은 code의 404와 구분하지 않는다 |

- `ErrorCode.fromStatus(422)`는 `NO_DATA`를 고르지 않는다. 상태를 가진 Spring MVC 예외의 422가 `NO_DATA`로 나가면 안 되므로 기존처럼 400 `INVALID_INPUT`으로 간다(`ErrorCodeTests`). 404는 공통 `NOT_FOUND`가 앞이라 그대로다.

## 고려한 대안
- **스케줄러·백그라운드 스레드로 AI를 폴링해 갱신**: 사용자가 보지 않는 작업도 AI를 계속 부르고, 요청 스레드가 아니라 `requestId`·MDC가 없다. 조회할 때 갱신하기로 했다(사용자 결정 1).
- **보관 기간을 마지막 갱신 기준으로**: 끝난 뒤에는 갱신이 없어 접수 기준과 같고, 진행 중인 작업이 계속 폴링되면 만료가 밀려 ADR-043의 "TTL" 뜻이 흐려진다. 접수 기준이 단순하고 예측 가능해 골랐다.
- **상한 초과 시 가장 오래된 작업을 상태와 관계없이 지움**: 진행 중 작업을 지우면 사용자가 보던 작업이 갑자기 404가 된다. 끝난 작업만 지우고 진행 중만 꽉 차면 거절한다(사용자 결정 2).
- **상한 초과 거절 코드를 새로 만들기(`AI_JOB_CAPACITY_EXCEEDED` 등)**: 명세·프론트(`InsightErrorCode`)에 없는 코드라 화면이 일반 실패로 그린다. 이미 있는 503 `AI_UNAVAILABLE`에 메시지만 바꿔 일시적 거절임을 알린다(코드 이름은 확인 필요).
- **AI가 404 `JOB_NOT_FOUND`를 주면 메모리 작업을 `FAILED`로 표시**: 알림·`error` 내용을 지어내야 하고 사용자에게 "실패"로 보인다. 작업이 없는 것이므로 404를 그대로 주고 다시 요청하게 한다.
- **`null` 필드를 그대로 응답에 남기기**: 대시보드 응답은 `null`을 남기지만(`conversionRate: null`) 작업 조회 응답의 `traceId`·`result`·`error`는 프론트 타입이 선택 필드(`?`)다. 키를 빼는 쪽이 `undefined` 검사와 맞다(확인 필요).
- **중복 방지를 DB(`idempotencyRecord`)로**: ADR-007로 AI 결과·작업은 DB에 저장하지 않는다. `Idempotency-Key`는 인사이트 명세에 없고, 기준이 "같은 기업·상품·기간의 진행 중 작업"이라 키 헤더로 풀 수 없다.
- **접수에 `Idempotency-Key`**: 같은 이유로 고르지 않았다.
- **키 해시로 고른 고정 잠금 64개**(처음 구현): 키마다 맵을 두지 않아 누수는 없지만, 다른 키가 같은 잠금을 쓰면 AI 접수(최대 8초)를 기다린다. 키별 잠금 + 사용 수 세기로 바꿔 같은 키만 기다리게 했다.
- **재접수 때 보관된 진행 중 작업을 갱신하지 않고 그대로 돌려줌**(처음 구현): 조회하는 사람이 없으면 AI가 끝낸 작업이 24시간 동안 진행 중으로 남아 새 분석을 만들 수 없다. 돌려주기 전에 한 번 갱신한다.

## 영향
- 바뀌는 것: `ai/job`·`insight` 패키지 신설, `ErrorCode`에 `NO_DATA`·`JOB_NOT_FOUND`, `dashboard/service/RequestedPeriod`(대시보드 동작 변화 없음), `application.properties`에 `rocket.ai.jobs.*`. 테스트 지원: `FakeAiServer.reset()`·`requests(method, path)`, `FakeAiServerConfiguration`(가짜 AI 서버를 컨텍스트에 연결, API 테스트·Cucumber 공용), `auth.feature` TC-AUTH-009 두 시나리오 연결(`@todo` 제거).
- 수정해야 할 문서: 백엔드 API 명세서 §11·§12(본문 `{from, to}` 규칙, 확인 순서, 중복 접수 응답, 응답 필드와 키 생략, `JOB_NOT_FOUND` 보관 24시간, 상한 초과 503), 공통 ADR-040·043(보관 기간·상한·접수 기준·갱신 방식), ADR-014(알림 채널은 구조화 로그). 이 저장소의 `2026-10-29-confluence-spec-gaps.md`·README에 반영했다.
- 후속: ROC-187(AI 입력 `input` 전달 방식과 이 접수 흐름의 연결), 알림 채널이 정해지면 `AiJobFailureNotifier` 구현 교체, 프론트 `ROC-62`(실제 API 연동) 때 필드 이름 확인.

## 확인 필요
- **보관 기간 24시간·상한 2,000건 확정**(ADR-043 미정). 접수 기준 TTL이 맞는지(마지막 갱신·마지막 조회 기준 대안).
- **운영자 알림 채널**: 지금은 ERROR 로그 `AI_JOB_FAILED`뿐이다. 로그 수집·알림 규칙을 누가 만들지(infra), Slack 등 채널이 정해지면 구현을 교체한다. ADR-014의 "3번 모두 실패"만 알릴지, AI가 준 `FAILED` 전부 알릴지(지금은 전부).
- ~~**AI 입력(`input`) 전달 방식(ROC-187)**~~: push로 확정되어 접수 본문에 `input`을 더했다(2026-11-04-insight-input.md).
- **결과 필드(ADR-037 제안)**: `result`는 AI가 준 JSON 그대로 전달한다. `conclusion`·`unit`·`generatedAt`·`next` 목록 등 ADR-037이 정해지면 AI가 채우므로 이 API는 바꾸지 않는다.
- **서버가 둘 이상일 때**: 메모리 보관은 서버마다 따로라, 접수한 서버와 다른 서버로 작업 조회가 가면 404 `JOB_NOT_FOUND`다(같은 작업을 다른 서버에서 중복 접수할 수도 있음). 지금은 서버 1대를 전제한다. 2대 이상이면 sticky 세션이나 공유 저장소(ADR-043 재검토)가 필요하다.
- **조회되지 않은 진행 중 작업이 보관 기간(24시간) 동안 남는다**: 접수 후 아무도 조회하지 않고 AI도 끝내지 않은(또는 끝난 뒤 조회되지 않은) 작업은 상한 정리 대상이 아닌 진행 중 작업이라, 한 기업이 기간만 바꿔 접수를 2,000번 하면(서로 다른 중복 키) 보관소가 진행 중 작업으로 꽉 차 **모든 기업의 새 접수가 503 `AI_UNAVAILABLE`**이 된다. 재접수·조회는 갱신해 끝난 작업을 정리 대상으로 만들지만 아무도 부르지 않으면 24시간을 기다려야 한다. 기업당 진행 중 상한, 오래된 진행 중 작업의 별도 만료(예: 1시간), 접수 요청 횟수 제한(429 `TOO_MANY_REQUESTS`)은 팀 합의가 필요하다(지금은 없음).
- **운영자 알림이 조회에 의존한다**: 갱신이 작업 조회·같은 키 재접수 때만 일어나므로, 아무도 조회하지 않으면 AI의 `FAILED`를 backend가 알지 못해 알림이 늦어지거나(보관 기간이 지나 사라지면) 없을 수 있다. 알림이 사용자 행동에 의존하지 않아야 하면 주기적 갱신(스케줄러)이나 AI 쪽 알림(webhook·AI 서버 자체 알림)이 필요하다(사용자 결정 1과 충돌하므로 팀 합의 필요).
- **중복 키가 요청 기간 그대로다(의도된 결정)**: 운영 기간 밖으로 넓힌 같은 결과(예: `from`을 진열일보다 앞당겨 보내거나 `to`를 오늘 뒤로 보냄)는 별개 작업이 되어 AI를 따로 부르고 보관소를 더 쓴다. 정규화 뒤 운영 기간으로 자른 기간을 키로 쓰면 줄일 수 있지만, AI에 보내는 `from`·`to`와 키가 달라져 응답과 키의 대응이 흐려져서 요청 기간 그대로 두었다(대시보드 `range`는 자른 기간을 돌려주지만 인사이트는 요청 기간을 보낸다).
- **상한 초과 거절 코드**: 503 `AI_UNAVAILABLE`(메시지만 바꿈)이 맞는지, 별도 코드(예: `AI_BUSY`)를 명세에 추가할지.
- **작업 조회 응답에서 `null` 필드를 키 생략**으로 한 것이 대시보드 응답 규칙(`null` 유지)과 다르다. 프론트가 `null`을 기대하면 알려 달라.
- **`createdAt` 필드**: 명세 §12에서 선택(`createdAt?`)이다. 항상 준다.
- **NO_DATA 기준**: 고유 조회자 0명(ADR-040). 대시보드의 "데이터 없음"(조회·구매 0건)과 다르다(구매만 있고 조회가 없는 기간). 맞춰야 하면 알려 달라.
- **AI `traceId`가 접수 응답에 없다**: 접수 응답에는 `traceId`가 없고(ai 접수 응답은 `jobId`·`type`·`status`), 작업 조회에서 받는다. 프론트의 "생성 중에도 실행 ID가 보이면 좋음"은 AI가 `RUNNING` 응답에 `traceId`를 줄 때 충족된다(ai 구현 확인 필요).
