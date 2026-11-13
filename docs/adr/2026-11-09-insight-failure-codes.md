# 실패한 인사이트의 오류 코드는 사용자용 두 갈래(NO_DATA / INSIGHT_FAILED)로 바꾸고, 실패 원인은 내부 로그에만 남김

- 상태: 확정 (저장소 결정. API 명세서·AI 서버 API 명세서·FE와 맞출 부분은 「확인 필요」)
- 날짜: 2026-11-09
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-213(이 작업), ROC-211(AI 최종 실패 코드, 완료), FE ROC-220(실패 화면 연동), QA ROC-225 · 공통 ADR-013(202 + 작업 조회, 작업 조회는 항상 200)·ADR-014(재시도는 AI 서버, 3번 모두 실패하면 운영자 알림)·ADR-040(접수 거절·`NO_DATA`)·ADR-045(AI 오류 변환)·ADR-048 · ai ADR [2026-11-09 인사이트 표본 부족 실패는 고유 조회자 0명일 때만](https://github.com/Rocket-Boyzz/ai/blob/develop/docs/adr/2026-11-09-insight-no-data-threshold.md) · ai `docs/api/insight-input.md` 8절 · [2026-11-04-insight-jobs.md](2026-11-04-insight-jobs.md) · [2026-11-05-ai-job-request-log.md](2026-11-05-ai-job-request-log.md)

## 배경
AI 인사이트가 최종 실패하면 사용자에게는 "표본 부족"과 "그 외" 두 갈래로 보여 주기로 했다(AI 인사이트 회의, ai ADR 배경). ROC-211로 AI 서버가 최종 실패 코드를 구분해 `GET /ai/v1/jobs/{jobId}`의 `error`로 돌려준다.

| AI 코드 | 상황 | `details` |
|---|---|---|
| `NO_DATA` | 표본 부족: 입력의 `고유 조회자 수`가 0이거나 없음. LLM을 부르지 않음 | `{}` |
| `INSIGHT_VALIDATION_FAILED` | 3번 시도했고 마지막 시도가 검증 실패 | `attempts`, `failedAttempts` |
| `AI_UNAVAILABLE` | LLM 일시 오류로 3번 실패, 또는 설정 오류로 바로 끝남 | `attempts`, `failedAttempts` |
| `INTERNAL_ERROR` | 그 밖의 예외 | `{}` |

`failedAttempts`는 `[{"attempt":1,"reasons":["schema: risk missing"]},{"attempt":2,"reasons":["llm: Timeout"]}]` 모양이다. 사유 문장 뒷부분에는 LLM 응답 속 항목 이름·값이 들어갈 수 있다. AI 서버가 이 값을 로그에 남기지 않는 이유도 같고, AI 입력 명세 8절은 backend가 이 값을 사용자에게 보여 주지 않고 내부 로그에만 쓰라고 적었다.

지금 backend(ROC-186)는 FAILED 작업의 AI 오류를 `AiErrorLimits`(크기 제한)만 거쳐 브라우저에 그대로 보냈다(`AiJobResponse`의 `error`). 그래서 (1) 브라우저가 AI 내부 코드(`INSIGHT_VALIDATION_FAILED` 등)와 AI가 쓴 문장·`failedAttempts`를 받고, (2) 운영자가 jobId로 실패 원인을 찾을 수 있는 곳은 `AI_JOB_FAILED` 한 줄(코드·시도 횟수만)뿐이었다. 완료 기준은 "각 원인이 맞는 사용자용 코드로 나오는 테스트"와 "jobId로 로그에서 자세한 원인을 찾을 수 있음"이다.

FE(frontend `src/pages/insights/insightFormat.ts`·`insightView.ts`, 읽기만 함)는 `error.code === "NO_DATA"`이면 표본 부족 화면, 그 밖이면 실패 화면을 그리고, 실패 화면은 `error.message`를 그대로 보이며, `error.details.attempts`가 있으면 "운영자에게 실패 알림을 보냈어요"를 함께 보인다. 실행 ID는 `job.traceId`, 없으면 `error.details.traceId` 순서로 읽는다.

## 결정

### 사용자 결정 (2026-11-09, 문주현)
1. **코드 이름**: 표본 부족은 접수 때 거절(`422 NO_DATA`)과 같은 **`NO_DATA`**, 그 외 실패는 **`INSIGHT_FAILED`**다.
   - AI `NO_DATA` → `NO_DATA`
   - AI `AI_UNAVAILABLE`·`INSIGHT_VALIDATION_FAILED`·`INTERNAL_ERROR`와 **모르는 코드·코드 없음·`error` 없음** → `INSIGHT_FAILED`
   - 같은 이름을 쓰므로 FE의 기존 `NO_DATA` 분기가 그대로 동작한다.
2. **응답 `error` 모양**(type=insight, 작업이 `FAILED`일 때): `{ code, message, details: { traceId?, attempts? } }`
   - `message`는 서버가 정한 한글 고정 문장이다. `NO_DATA`는 접수 거절의 `ErrorCode.NO_DATA` 문구 "아직 수집된 반응이 없습니다."와 같고, `INSIGHT_FAILED`는 "인사이트를 만들지 못했습니다. 잠시 후 다시 시도해 주세요."다.
   - `failedAttempts`, AI가 쓴 `message`, 그 밖의 AI `details`는 브라우저에 보내지 않는다.
   - `details.attempts`는 AI가 `error.details.attempts`를 정수로 줬을 때만 싣는다. `NO_DATA`는 AI가 주지 않으므로 없고, FE의 "운영자에게 실패 알림을 보냈어요" 문구도 나오지 않는다.
   - `details.traceId`는 작업의 `traceId`(없으면 `error.details.traceId`)가 식별자 모양(`[A-Za-z0-9_.:-]{1,128}`, 기존 로그와 같은 검사)일 때만 싣는다. 모양이 이상하면 `(unrecognized)`로 바꾸지 않고 키를 뺀다.
   - 값이 없는 키는 뺀다(`details`는 비어도 `{}`로 둔다).
3. **로그 범위는 사유 종류까지만**: 내부 로그에는 jobId, requestId, traceId, type, AI 코드, 사용자 코드, 시도별 사유 종류만 남긴다. 사유 종류는 사유 문장에서 첫 ':' 앞의 토큰이고, `llm`일 때만 뒤의 예외 종류 이름(영문자로 시작하는 `[A-Za-z][A-Za-z0-9_.]{0,63}`, 숫자뿐인 `429` 같은 값은 제외)을 덧붙인다. LLM 문장·한글 문장·숫자를 로그에 쓰지 않고 길이를 제한한다.
4. **적용 범위**: 코드 매핑과 응답 변경은 **type=insight에만** 적용한다. 1차 아이디어 분석·설명 초안은 FE가 AI 코드로 읽으므로 지금 동작(AI 오류를 그대로 전달)을 유지한다. 운영자 알림 대상(`FAILED` 전부)과 접수 단계 오류(422 `NO_DATA`, 503 `AI_BUDGET_EXCEEDED` 등)도 바꾸지 않는다.
5. **운영자 알림 `AI_JOB_FAILED`의 `code=`도 검사한다**(사용자 결정, 2026-11-09, 같은 작업 안에서 처리): AI가 준 code를 그대로 남기던 것을 `[A-Za-z0-9_]{1,64}`로 검사해, 어긋나면(줄바꿈·한글·공백·`=`·65자 이상·빈 문자열) `(unrecognized)`로 남긴다. 모르는 code(`null`)는 그대로 `null`이다. 줄의 키 순서·이름은 그대로이고 값만 바뀐다. 이 줄은 모든 종류(insight·idea_analysis·intro_draft)가 쓰는 공통 알림이라 모든 종류에 적용한다. `AI_JOB_FAILURE_DETAIL`의 `aiCode`와 같은 검사(`AiJobLog.errorCode`)다.

### 1. 구현 구조
| 클래스 | 역할 |
|---|---|
| `ai/job/service/InsightFailureMapper` | AI 오류 → 사용자용 오류(`code`·고정 `message`·`details`). 순수 함수라 단위 테스트가 쉽다 |
| `ai/job/service/FailureReasonKinds` | `failedAttempts` → 로그용 사유 종류 문자열 |
| `ai/job/service/AiJobErrorDetails` | 작업·오류에서 traceId·attempts를 꺼내는 규칙(기존 `AiJobService`의 private 메서드를 옮겨 운영자 알림과 새 코드가 같이 씀) |
| `ai/job/service/AiJobLog.insightFailureDetail` | `AI_JOB_FAILURE_DETAIL` 로그 한 줄 |
| `ai/job/service/AiJobService.view` | 응답을 만들 때 실패한 인사이트의 오류를 매퍼로 바꿔 `AiJobResponse.from(job, insightId, error)`에 넘김 |

- **어디서 바꾸는가**: 보관소(`StoredAiJob.error`)에는 AI의 원래 오류를 그대로 두고, **응답을 만들 때만** 바꾼다. 로그가 AI 코드와 `failedAttempts`를 써야 하기 때문이다. 같은 작업을 다시 조회해도 같은 결과이고(순수 함수), 인사이트 완료 결과 저장 등 다른 후처리와 얽히지 않는다.
- **로그는 별도 줄**: 기존 `AI_JOB_FAILED`(운영자 알림)는 그대로 두고 `AI_JOB_FAILURE_DETAIL`을 한 줄 더한다.
  ```
  AI_JOB_FAILURE_DETAIL jobId=<jobId> type=insight traceId=<traceId> aiCode=<AI 코드> userCode=<사용자 코드> reasons=<사유 종류> requestId=<requestId>
  ```
  - 이유: (a) 알림 채널이 Slack 등으로 바뀌어 `AiJobFailureNotifier` 구현이 교체돼도 원인 기록은 남아야 한다. 그래서 알림 구현 밖(`AiJobService`)에서 남긴다. (b) `AI_JOB_FAILED`는 로그 수집·알림 규칙이 찾는 한 줄이라 필드를 늘려 형식을 흔들지 않는다. (c) `AiJobLog`가 이미 INFO 형식을 모아 두는 곳이다.
  - 레벨은 WARN이다. ERROR로 하면 알림 규칙이 ERROR를 잡을 때 한 실패에 두 번 알림이 갈 수 있다.
  - 남기는 순간은 지금과 같다. 보관소가 진행 중 작업을 `FAILED`로 바꾼 것을 처음 본 호출 하나가 `AI_JOB_FAILED` 바로 뒤에 한 번 남기고, 같은 작업의 반복·동시 조회에는 다시 남기지 않는다. 대상은 type=insight뿐이다.
- `reasons` 모양: `1:schema+banned,2:llm:Timeout`(시도 번호는 AI가 준 값이 아니라 목록 순서, 시도 안의 사유는 `+`로 이음). 종류 토큰은 `[A-Za-z][A-Za-z0-9_-]{0,31}`일 때만 남기고 아니면 `other`, ':'이 없는 사유도 `other`다. 최대 5시도·시도당 5사유·전체 200자(넘으면 끝에 `...`)이고, 사유를 뽑지 못하면 `none`이다.
- `aiCode`는 `[A-Za-z0-9_]{1,64}`가 아니면 `(unrecognized)`, `traceId`는 기존 검사(`AiJobLog.traceId`)를 그대로 쓴다. 줄바꿈으로 가짜 로그 줄을 만들 수 없다.

### 2. 응답 예 (type=insight, `FAILED`)
```json
{
  "jobId": "job-1",
  "type": "insight",
  "status": "FAILED",
  "traceId": "run-9",
  "createdAt": "2026-11-09T03:00:00Z",
  "error": {
    "code": "INSIGHT_FAILED",
    "message": "인사이트를 만들지 못했습니다. 잠시 후 다시 시도해 주세요.",
    "details": { "traceId": "run-9", "attempts": 3 }
  }
}
```
표본 부족이면 `"error": { "code": "NO_DATA", "message": "아직 수집된 반응이 없습니다.", "details": { "traceId": "run-9" } }`다. 작업 조회는 항상 HTTP 200이다(ADR-013).

## 고려한 대안
- **AI 코드를 그대로 전달**(지금 동작): 브라우저가 AI 내부 코드와 `failedAttempts`의 LLM 응답 조각을 받는다. 고르지 않았다.
- **표본 부족에 새 코드 이름(`INSUFFICIENT_SAMPLE` 등)**: FE의 기존 `NO_DATA` 분기를 고쳐야 하고, 접수 거절과 같은 사용자 상황에 코드가 둘이 된다. 같은 이름을 쓰기로 했다(`ErrorCode.fromStatus(422)`의 `NO_DATA` 제외 규칙은 접수·Spring 예외 쪽 얘기라 영향 없음).
- **`INSIGHT_VALIDATION_FAILED`·`AI_UNAVAILABLE`을 사용자 코드로 따로 두기**: 사용자가 할 수 있는 행동이 같고(다시 시도), 내부 원인은 로그로 구분한다. FE가 갈래를 둘로만 보여 주기로 했다.
- **보관할 때(`InsightResultHandler` 등 인사이트 훅)** 바꾸기: 보관소에 AI의 원래 오류가 사라져 로그를 쓸 수 없고, 훅 인터페이스를 늘려야 한다. 응답할 때 바꾸는 쪽이 단순하다.
- **`AI_JOB_FAILED` 한 줄에 필드 추가**: 알림 규칙이 찾는 줄의 형식이 바뀌고, 알림 구현이 교체되면 원인 기록도 같이 사라진다.
- **사유 문장을 마스킹해서 로그에 남기기**: 한글·숫자·응답 조각을 걸러내는 규칙이 복잡하고 빠뜨리기 쉽다. 종류 토큰만 남기는 쪽이 안전하다(사용자 결정 3).
- **`details.attempts`를 작업의 최상위 `attempts`로도 채우기**: 최상위 값은 진행 중 시도 횟수일 수 있어 `NO_DATA`에도 붙을 수 있다. 오류 `details`에 AI가 준 값만 쓴다(운영자 알림은 지금처럼 최상위 값을 먼저 쓴다).

## 영향
- 바뀌는 것: type=insight의 `FAILED` 작업 조회 응답의 `error`. 이전에는 AI의 `code`·`message`·`details`였다. FE가 `INSIGHT_VALIDATION_FAILED`·`AI_UNAVAILABLE`로 분기했다면 `INSIGHT_FAILED`로 바꿔야 한다(FE ROC-220).
- 안 바뀌는 것: 설명 초안·1차 분석의 `error`, `AI_JOB_FAILED` 한 줄의 형식(키 순서·이름. 식별자 모양이 아닌 `code`만 `(unrecognized)`로 바뀜, 결정 5), 접수 단계 오류, 알림 대상.
- 코드: 위 표의 클래스, `AiJobResponse.from(job, insightId, error)` 추가, 운영자 알림이 쓰던 traceId·attempts 추출을 `AiJobErrorDetails`로 이동(동작 같음).
- 테스트: `InsightFailureMapperTests`·`FailureReasonKindsTests`·`AiJobFailureDetailLogTests`(단위, 한글·숫자·줄바꿈·긴 사유·':' 포함 입력), `InsightFailureApiTests`(4개 AI 코드·모르는 코드·코드 없음·`error` 없음, `failedAttempts`·AI 문장이 응답·로그에 없음, 로그 한 줄·한 번), `AiJobApiTests`(기존 FAILED 오류 검증 갱신), `IntroDraftApiTests`(다른 종류는 AI 오류 그대로·상세 로그 없음).
- `.feature` 시나리오가 없다. `TC 시나리오 없음: ROC-213 — 실패한 인사이트 작업 조회가 AI 코드별로 사용자용 코드(NO_DATA / INSIGHT_FAILED)를 주고, 실패 원인이 jobId로 로그에 남는다.`
- 문서: README(작업 조회·로그 표), `2026-10-29-confluence-spec-gaps.md`(§12 오류 표 항목), [2026-11-04-insight-jobs.md](2026-11-04-insight-jobs.md)의 "AI 오류를 그대로 전달" 부분을 이 결정이 일부 대체함.

## 확인 필요
- **FE ROC-220 연동**: 코드 값(`NO_DATA`·`INSIGHT_FAILED`), `message`(서버 고정 문장을 그대로 보이는지), `details`(`traceId`·`attempts`의 의미와 `attempts`가 있을 때만 "운영자에게 실패 알림" 문구를 보이는 것)가 FE 기대와 맞는지. 이 결정은 frontend 코드를 읽기만 하고 바꾸지 않았다.
- **명세서 오류 표**: 백엔드 API 명세서 §11·§12와 AI 서버 API 명세서 §6의 오류 표에 `INSIGHT_FAILED`와 위 응답 모양, `NO_DATA` 조건(0명이거나 값 없음)·`failedAttempts` 형식을 반영해야 한다(Confluence는 확인 후 반영, ai ADR의 같은 후속 작업). 이 저장소에서는 `2026-10-29-confluence-spec-gaps.md`에 적었다.
- **접수 단계 `NO_DATA` 기준**: backend 접수는 대시보드 계산의 고유 조회자 0명(`core.uniqueViewers`)이고 AI의 `NO_DATA`도 `고유 조회자 수`가 0이거나 없음이라 기준은 같다. 접수 단계에서 0명을 먼저 거르므로 AI의 `NO_DATA` 실패가 실제로 나오는 경로가 있는지는 확인하지 못했다(ai ADR의 "확인 필요"에 대한 backend 쪽 답). 둘의 기준을 계속 같게 둘지 확인한다.
- **ADR-014 "3번 모두 실패하면 알림" vs 구현 "`FAILED` 전부 알림"**: 구현은 `AI_JOB_FAILED`를 AI가 준 `FAILED` 전부에 남긴다(`NO_DATA`는 재시도 없이 바로 끝나 3번이 아니다). `NO_DATA`·설정 오류로 바로 끝난 `AI_UNAVAILABLE`도 알릴지 정해야 한다. 이 작업은 알림 대상을 바꾸지 않았다.
- **알림이 조회에 의존**: 갱신이 작업 조회·같은 키 재접수 때만 일어나므로(2026-11-04-insight-jobs.md 사용자 결정 1) 아무도 조회하지 않은 실패는 `AI_JOB_FAILED`와 `AI_JOB_FAILURE_DETAIL`이 모두 남지 않는다. 지금 구조에서 해결되지 않는다.
- **공통 ADR 기록 여부**: 사용자용 오류 코드(`NO_DATA`·`INSIGHT_FAILED`)와 응답 모양은 FE·AI 문서에도 걸리는 결정이라 공통 ADR로 올릴지 정해야 한다. 올리면 ADR-013·040·045를 함께 갱신한다.
