# AI 작업 요청 로그: requestId → jobId → traceId로 찾는 INFO 로그 3종(ACCEPTED·REUSED·UPDATED)

- 상태: 확정(ai 쪽이 같은 requestId·jobId를 남기는지는 미확인, 아래 「확인 필요」)
- 날짜: 2026-11-05
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-118(이 작업), ROC-185(AI 서버 클라이언트, `X-Request-Id` 전달, [2026-11-04-ai-server-client.md](2026-11-04-ai-server-client.md)), ROC-186(작업 보관·조회·`AI_JOB_FAILED`, [2026-11-04-insight-jobs.md](2026-11-04-insight-jobs.md)), ROC-196(설명 초안, [2026-11-04-intro-draft.md](2026-11-04-intro-draft.md)), ROC-195(1차 분석, [2026-11-04-idea-analysis.md](2026-11-04-idea-analysis.md)), ROC-106(접근 로그·requestId 줄 앞 표시, [2026-11-02-request-error-logging.md](2026-11-02-request-error-logging.md)), ROC-83(ai 쪽 로그, 조승현) · 공통 ADR-013(202 + 작업 조회)·ADR-019(requestId를 `X-Request-Id`로 전달)

## 배경
Jira ROC-118의 완료 기준은 "하나의 requestId로 BE 로그와 해당 AI 작업(jobId·traceId)을 찾을 수 있다"이다.

이미 되어 있던 것:
- `RequestIdFilter`가 요청마다 requestId를 만들어 MDC·응답 헤더 `X-Request-Id`에 둔다. 요청 중 남긴 줄 앞에는 `[req_…]`가 붙고, `AccessLogFilter`가 요청마다 접근 로그 한 줄을 남긴다(ROC-106).
- `AiServerClient`가 AI 서버 호출마다 같은 requestId를 `X-Request-Id`로 보낸다(ROC-185). 1차 분석의 네이버 단계(백그라운드 스레드)도 조회 요청의 requestId를 MDC·`X-Request-Id`·로그에 jobId와 함께 쓴다(ROC-195).
- 실패한 작업은 `AI_JOB_FAILED jobId traceId … requestId`가 한 번 남는다(ROC-186).

비어 있던 것:
- 접수 성공 로그가 없었다. 인사이트·설명 초안·1차 분석이 작업을 보관한 뒤 아무것도 남기지 않아, 접수 requestId에서 jobId로 넘어갈 수 없었다(응답 본문에만 있다).
- 조회 갱신 로그가 없었다. 작업이 성공으로 끝나면 traceId가 어디에도 남지 않았다.
- 인사이트가 진행 중 작업을 재사용해 돌려줄 때 어느 jobId를 줬는지 남지 않았다.

## 결정

### 1. 로그 이벤트 3종 (INFO, 로거 `ai.job.service.AiJobLog`)
형식은 `AI_JOB_FAILED`와 같이 이벤트 이름 + `key=value` 한 줄이다. 세 접수 서비스와 작업 조회가 같은 형식을 쓰도록 `ai/job/service/AiJobLog` 한 곳에 둔다.

| 이벤트 | 형식 | 남기는 시점 |
|---|---|---|
| `AI_JOB_ACCEPTED` | `AI_JOB_ACCEPTED jobId={} type={} status={} requestId={}` | 인사이트·설명 초안·1차 분석이 AI 접수 응답을 보관소(`AiJobStore.add`)에 **보관한 직후** 한 번. 보관하지 못했으면(jobId 모양 이상·이미 있는 jobId) 남기지 않는다 |
| `AI_JOB_REUSED` | `AI_JOB_REUSED jobId={} type={} status={} requestId={}` | 인사이트 접수가 같은 기업·상품·기간의 진행 중 작업을 새로 만들지 않고 돌려줄 때. 돌려주기 전 갱신이 실패해 보관된 작업을 그대로 돌려줄 때도 남긴다 |
| `AI_JOB_UPDATED` | `AI_JOB_UPDATED jobId={} type={} from={} to={} traceId={} requestId={}` | `AiJobService.refresh`가 AI 응답을 보관소에 반영한 뒤, **상태가 바뀌었거나 traceId가 달라졌을(처음 알게 된 경우 포함) 때만** 한 번. 작업 조회와 인사이트 재접수 갱신 모두 이 경로다 |

- `status`·`from`·`to`는 내부 상태 그대로다. 1차 분석의 `WAITING`도 `RUNNING`으로 바꾸지 않고 적는다(응답과 달리 내부 로그다).
- `UPDATED`의 `requestId`는 **그 조회 요청의 값**이다. 접수 때의 requestId와 다르므로 jobId로 이어 찾는다.
- `UPDATED`의 `traceId`는 작업의 traceId, 없으면 오류 `details.traceId`다(`AI_JOB_FAILED`와 같은 대체값). AI가 FAILED에서 traceId를 details에만 주는 경우에도 두 줄이 같은 값을 남긴다. 바뀜 판단은 보관소의 최상위 traceId로만 해서, 이미 끝난 작업을 다시 갱신해도 다시 남지 않는다.
- `FAILED`로 바뀐 갱신은 `AI_JOB_UPDATED … to=FAILED`(INFO) 다음에 기존 `AI_JOB_FAILED`(ERROR, 운영자 알림)가 남는다. 알림 형식은 바꾸지 않았고 traceId 검사만 더했다(3절).
- 접수 응답부터 `FAILED`인 설명 초안·1차 분석은 `AI_JOB_ACCEPTED … status=FAILED` 다음에 `AI_JOB_FAILED`가 남는다.
- **접수 응답부터 `FAILED`인 작업은 traceId를 알 수 없다**(접수 응답에 traceId가 없고, 끝난 작업이라 조회가 AI를 다시 부르지 않는다). 이때 AI 서버 로그는 접수 requestId(`X-Request-Id`)로 찾는다.

### 2. 폴링마다 남기지 않는 이유
- 화면이 진행 중 작업을 2초마다 조회한다(API 명세서 §12 제안). 매번 남기면 작업 하나가 1분에 30줄이고, 같은 내용이 반복돼 찾을 때 도움이 되지 않는다. 접근 로그가 이미 조회 요청마다 한 줄(`GET /api/v1/ai-jobs/{jobId} 200`)을 남긴다.
- 상태 전이와 traceId만 있으면 "언제 어느 상태가 됐고 어느 실행(trace)인지"를 알 수 있다.
- 이전 값은 `AiJobStore.apply`가 같은 잠금 안에서 `Update.previousStatus`·`Update.previousTraceId`로 돌려준다. 같은 작업을 동시에 조회해도 바뀐 것을 처음 반영한 호출 하나만 남긴다(`newlyFailed`와 같은 방식).

### 3. 남기지 않는 것
- 한 줄 소개, 상품 입력(이름·핵심 특징·설명), AI `result`, 오류 `message`·`details` 원문, 기업 ID·상품 ID. 식별자만 남긴다(README 「로그」의 남기지 않는 것과 같다).
- jobId는 보관 전에 `[A-Za-z0-9_-]{1,64}`로 검사한 값, type은 상수, requestId는 `RequestIdFilter`가 만든 값이라 그대로 남긴다.
- **traceId만 AI가 준 문자열 그대로다.** `[A-Za-z0-9_.:-]{1,128}`이 아니면 `(unrecognized)`로 바꾼다(`AiJobLog.traceId`, `AiServerClient`가 인증 실패 code를 남길 때와 같은 방식). 줄바꿈이 든 값으로 로그 줄을 꾸밀 수 없게 하기 위해서다. 모르면 `null`이다. 운영자 알림 `AI_JOB_FAILED`(`LoggingAiJobFailureNotifier`)도 같은 검사를 쓴다. (ROC-213부터 `AI_JOB_FAILED`의 `code=`도 AI가 준 문자열이라 `[A-Za-z0-9_]{1,64}`가 아니면 `(unrecognized)`로 남긴다. `null`은 그대로 `null`. `AiJobLog.errorCode`, 모든 작업 종류. → [2026-11-09-insight-failure-codes.md](2026-11-09-insight-failure-codes.md))

### 4. requestId → jobId → traceId로 찾는 법
1. 프론트가 받은 접수 응답 헤더 `X-Request-Id`(또는 오류 본문 `error.requestId`)를 받는다.
2. `grep "AI_JOB_ACCEPTED.*requestId=req_…"`(또는 `[req_…]`)로 접수 줄을 찾아 `jobId`를 얻는다. 같은 `[req_…]` 줄에 접근 로그·오류 로그도 함께 있다. 인사이트 재접수면 `AI_JOB_REUSED`다.
3. `grep "jobId=<jobId> "`로 그 작업의 `AI_JOB_UPDATED`(상태 전이·각 조회의 requestId)와 `AI_JOB_FAILED`, 1차 분석 네이버 단계 로그를 찾는다. traceId는 `AI_JOB_UPDATED`의 `traceId`에서 얻는다(FAILED면 오류 details의 값까지 반영돼 `AI_JOB_FAILED`와 같다). 접수 응답부터 FAILED인 작업은 traceId가 없으므로 4번의 `X-Request-Id`로 찾는다.
4. `traceId`로 LangSmith(실행 추적)와 AI 서버 로그를 찾는다. AI 서버 로그는 backend가 보낸 `X-Request-Id`(접수·각 조회의 requestId)로도 찾을 수 있다(ai 쪽이 남기는 경우, 「확인 필요」).

```bash
grep "AI_JOB_ACCEPTED.*requestId=req_25772636bf21" app.log   # → jobId=job-7f…
grep "jobId=job-7f… " app.log                                  # → AI_JOB_UPDATED … traceId=…
```

## 고려한 대안
- 매 조회마다 `AI_JOB_POLLED`를 남김: 2절 이유로 고르지 않았다.
- 상태가 바뀔 때만 남기고 traceId 변화는 보지 않음: 성공한 작업은 traceId가 처음 생길 때 상태가 같이 바뀌지 않을 수 있고(CREATED에서 이미 traceId가 오는 경우 등), AI가 재시도해 trace가 바뀌면 마지막 실행을 찾을 수 없다. traceId가 달라졌을 때도 남긴다.
- 서비스마다 로그 문장을 직접 씀: 형식이 갈라질 수 있어 helper 하나에 둔다.
- 접수 로그를 `AiJobStore.add` 안에서 남김: 보관소는 requestId를 모르고, 재사용(REUSED)과 구분할 수 없다.

## 영향
- 새 클래스 `ai/job/service/AiJobLog`. `AiJobStore.Update`에 `previousStatus`·`previousTraceId`를 더했다(레코드 생성자가 바뀜, 쓰는 곳은 보관소 안뿐).
- `LoggingAiJobFailureNotifier`가 traceId를 `AiJobLog.traceId`로 검사한다(식별자 모양이 아니면 `(unrecognized)`). ROC-213부터 `code`도 `AiJobLog.errorCode`로 검사한다.
- `InsightService`·`IntroDraftService`·`IdeaAnalysisService`가 보관 직후 `AiJobLog.accepted`를, `InsightService`가 재사용 때 `AiJobLog.reused`를, `AiJobService.refresh`가 `AI_JOB_UPDATED`를 남긴다. API 응답은 바뀌지 않는다.
- README 「로그」 표와 「requestId로 찾는 법」에 반영했다.
- 테스트: `AiJobRequestLogApiTests`(인사이트 접수·조회·재사용), `IntroDraftApiTests.requestAndJobLogs`, `IdeaAnalysisSubmitApiTests.acceptedLogLinksRequestIdToJobId`, `AiJobServiceProgressHandlerTests.updatedLogOnlyOnChange`(WAITING·`(unrecognized)`), `AiJobStoreTests.updateCarriesPreviousValues`, `AiJobUpdatedLogTests`(같은 전이 두 번·traceId만 바뀜·details traceId·UPDATED→FAILED 순서), `LoggingAiJobFailureNotifierTests`(줄바꿈 traceId), `AiJobRequestLogApiTests`의 갱신 실패 시 REUSED·보관 거절 시 ACCEPTED 없음.

## 확인 필요
- ai 쪽(ROC-83, 조승현)도 받은 `X-Request-Id`와 jobId를 로그에 남기는지. 남기지 않으면 4절의 AI 서버 로그 검색은 traceId(LangSmith)로만 된다.
- 로그 보관 기간·JSON 전환은 ROC-106과 같이 미정이다.
- (해결) `AI_JOB_FAILED`의 traceId가 AI 값 그대로 남던 것: 같은 `(unrecognized)` 검사를 이 작업에서 적용했다(3절).
