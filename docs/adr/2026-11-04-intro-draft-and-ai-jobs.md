# 상품 설명 초안 생성 접수(`POST /intro-drafts`)와 공통 AI 작업 저장소·조회(`GET /ai-jobs/{jobId}`): backend jobId, 조회 때 당겨 오기, 메모리 TTL 1시간·1000개

- 상태: 확정(AI 입력 계약·TTL·상한 값·운영자 알림 채널은 미정, 아래 「확인 필요」)
- 날짜: 2026-11-04
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-196(이 작업), ROC-195(1차 분석, 이 저장소·조회를 씀)·ROC-186(인사이트, 이 저장소·조회를 씀)·ROC-89(ai 설명 초안 에이전트, 미구현)·ROC-97(운영자 알림), Confluence 백엔드 API 명세서 §6 `POST /intro-drafts`·§12 `GET /ai-jobs/{jobId}`(3440715, 초안) · AI 서버 API 명세서 §5(3440724, 초안) · 공통 ADR-007(AI 결과 DB 저장 안 함)·ADR-013(202 + 작업 조회)·ADR-014(재시도·3번 실패 알림)·ADR-033(제안: companyDescription 삭제, keyFeatures)·ADR-043(제안: 작업 상태는 backend 메모리 TTL), `2026-11-04-ai-server-client.md`, `2026-10-29-product-draft-api.md`, `2026-11-03-revision-key-features.md`, `2026-11-03-product-total-amount.md`

## 배경
상품 등록 화면은 기업이 입력한 상품 정보로 소비자용 소개문 초안을 AI에 만들게 한다(FR-016). 명세서 §6은 `POST /intro-drafts`를 202로 접수하고 결과를 작업 조회(§12 `GET /ai-jobs/{jobId}`)로 돌려주며 초안은 저장하지 않는다고 한다. 작업 조회는 1차 분석(ROC-195)·인사이트(ROC-186)도 같이 쓰는데, 작업 상태를 어디에 둘지(ADR-043 제안: Redis 없이 backend 메모리에 TTL), 보관 기간·크기 상한, AI 작업 ID를 그대로 보일지는 문서에 없다. 이 작업에서 처음으로 작업 조회가 필요해 공통 구현을 먼저 만든다.

문서 내용:
- §6: 202 `{ jobId, type: "intro_draft", status: "CREATED", statusUrl: "/api/v1/ai-jobs/{jobId}" }`, 결과 `{ description, productCheck: { result, hits }, unknownNumbers, traceId }`. "백엔드는 categoryId를 카테고리 이름으로 바꿔 AI 서버의 `POST /ai/v1/intro-drafts`를 부르고, 결과를 그대로 돌려줍니다." 오류 400 `REQUIRED_FIELD_MISSING`, 503 `AI_UNAVAILABLE`·`AI_BUDGET_EXCEEDED`.
- §12: 만든 기업인지 확인. 진행 중 `{ jobId, type, status, traceId, createdAt }`, 완료 `+result`, 실패 `+error { code, message, details }`, 모두 200. 403 `FORBIDDEN_COMPANY`, 404 `JOB_NOT_FOUND`(없거나 보관 기간이 지난 작업).
- AI §5: 요청 `{ name, categoryName, price, unitLabel, companyDescription, keywords }`. 단 ADR-033(제안)이 `companyDescription`을 없애고 "설명 초안 입력은 상품 정보와 keyFeatures"로 바꿨다. ai 쪽 설명 초안(ROC-89)은 아직 구현 전이다.
- ADR-014: backend는 재시도하지 않고, 금지어가 든 초안을 다시 만들지 않으며, 3번 실패한 작업은 backend가 운영자 알림(실행 ID·기능·실패 사유·시각, 개인 데이터 제외)을 남긴다. 알림 채널은 미정.

## 결정

### 1. 공통 AI 작업 저장소 (`com.naeilmarket.rocket.aijob`)
| 클래스 | 역할 |
|---|---|
| `config/AiJobProperties` | `rocket.ai.job-ttl`·`rocket.ai.job-max-entries` |
| `persistence/AiJobStore` | 메모리 저장소(`ConcurrentHashMap`). jobId 발급, 자리 예약(`reserve()` → `Slot`), 조회·교체·삭제, 만료 정리 |
| `persistence/AiJobEntry` | 불변 record. `jobId, type, companyId, aiJobId, status, traceId, result, error, createdAt, updatedAt` |
| `service/AiJobService` | `create(companyId, type, submit)`·`find(account, jobId, requestId)`. ROC-195·186이 그대로 쓴다 |
| `controller/AiJobController` | `GET /api/v1/ai-jobs/{jobId}` |
| `dto/AiJobAcceptedResponse`·`AiJobResponse` | 접수 202 응답, 작업 조회 200 응답 |

- **backend가 자기 jobId를 만든다**: `job_` + `SecureRandom` 영소문자·숫자 20자(약 103비트). AI 서버의 jobId(`aiJobId`)는 저장소 안에만 두고 응답에 내지 않는다. 이유: 1차 분석(ROC-195)처럼 backend 작업 하나가 AI 작업 여러 개를 묶을 수 있고, AI 서버 jobId 형식이 바뀌어도 브라우저 계약이 그대로다. 추측하기 어려운 값이라 다른 기업이 남의 jobId를 짐작하기도 어렵다(그래도 소유 확인은 한다).
- 항목은 불변 record이고 갱신은 교체(`ConcurrentHashMap.computeIfPresent`로 "읽은 항목과 같은 객체일 때만" 바꾸기)다. 같은 작업을 동시에 조회해도 한쪽 결과만 저장되고, FAILED로 바뀌는 순간은 한 번만 잡힌다.
- 설정: `rocket.ai.job-ttl`(기본 `1h`, **마지막 갱신 시각 `updatedAt` 기준**), `rocket.ai.job-max-entries`(기본 `1000`). 0 이하면 기동하지 않는다. 진행 중 작업의 `updatedAt`은 조회 때 **AI 조회가 성공해야** 바뀐다. 화면이 폴링하고 AI가 응답하는 동안은 지워지지 않지만, AI 장애(503·504)가 보관 기간보다 길게 이어지면 진행 중 작업도 만료된다(조회하면 404 `JOB_NOT_FOUND`). AI 조회를 기다리는 사이 보관 기간이 지났어도 아직 정리되지 않은 항목은 갱신으로 살아난다(폴링 중인 작업이라 의도한 동작).
- 만료 항목은 조회·생성 때 지운다(별도 스케줄러 없음). 만료된 항목은 조회 결과에서도 없는 것으로 본다.
- **가득 차면 새 작업을 거절한다**: 생성 때 만료를 지운 뒤에도 (저장 수 + AI 호출 중인 예약 수)가 상한 이상이면 **AI를 부르기 전에** 429 `TOO_MANY_REQUESTS`다. 살아 있는 작업은 내쫓지 않는다. 자리는 AI 접수 전에 예약하고, 접수가 실패하면 예약을 돌려준다(AI 호출은 잠금 밖에서 한다).
- 서버 메모리라 재기동하면 작업이 사라지고(조회하면 404 `JOB_NOT_FOUND`), 서버를 여러 대 두면 다른 서버의 작업을 찾지 못한다. ADR-043(제안)이 받아들인 한계다. 지금 배포는 backend 한 대다.

### 2. `GET /api/v1/ai-jobs/{jobId}` (기업만)
확인 순서(앞에서 걸린 하나만 응답):
1. 토큰 없음 401 `UNAUTHORIZED`, 기업 아님 403 `FORBIDDEN`(경로 규칙 `/ai-jobs/**` + `Ownership.requireCompany`)
2. jobId가 `job_[a-z0-9]{20}` 모양이 아님·없음·만료 → 404 `JOB_NOT_FOUND`(새 `ErrorCode`, "AI 작업을 찾을 수 없습니다. 보관 기간이 지났을 수 있으니 다시 요청해 주세요."). 모양을 먼저 보므로 이상한 값으로 저장소를 뒤지거나 AI를 부르지 않는다.
3. 다른 기업의 작업 → 403 `FORBIDDEN_COMPANY`(결과·상태를 응답에 넣지 않고 AI도 부르지 않는다)
4. 상태가 `CREATED`·`RUNNING`이면 `AiServerClient.getJob(aiJobId, requestId)`로 새로 받아 `status`·`traceId`·`result`·`error`·`updatedAt`을 바꾼다(**조회 때 당겨 오기**, 백그라운드 폴링 없음). `COMPLETED`·`FAILED`는 AI를 부르지 않고 저장값을 준다.
   - AI가 404 `JOB_NOT_FOUND`(AI 쪽 보관 기간이 지남 등)를 주면 항목을 지우고 그 오류를 그대로 전달한다. 다음 조회는 backend의 404 `JOB_NOT_FOUND`다.
   - 그 밖의 AI 호출 오류(503 `AI_UNAVAILABLE`, 504 `AI_TIMEOUT`, 전달된 5xx)는 항목을 바꾸지 않고 그대로 전달한다. 화면의 다음 폴링이 재시도 역할을 한다(ADR-014, backend 재시도 없음).
응답(200): `{ jobId, type, status, traceId, createdAt, result?, error? }`
- `jobId`는 backend jobId, `type`은 backend가 정한 종류(`intro_draft` 등). `traceId`는 AI가 준 값이고 없으면 `null`로 **늘 포함**한다. `createdAt`은 ISO 8601 UTC.
- `result`는 `COMPLETED`일 때만 넣고 AI 결과 JSON을 **그대로** 준다(해석·검증하지 않음, §6 "결과를 그대로 돌려줍니다"). AI가 결과를 주지 않았으면 `null`.
- `error`(`{ code, message, details }`)는 `FAILED`일 때만 넣는다. 값은 AI가 준 것(클라이언트가 message 500자·details 8KB로 제한, `2026-11-04-ai-server-client.md`)이고, AI가 주지 않았으면 `null`(만들어 넣지 않음).

### 3. 3번 실패 알림 자리: WARN 로그 한 줄
- 작업이 `FAILED`로 바뀌는 순간 한 번만 WARN 로그를 남긴다(`AI job failed (operator alert): jobId=… type=… traceId=… code=… attempts=…`). 조회 갱신으로 바뀔 때와, AI 접수 응답부터 `FAILED`일 때(그 자리에서) 남긴다. 같은 작업을 다시 조회해도 다시 남기지 않는다.
- AI 서버가 FAILED를 주는 것은 최초 포함 3번 실패 뒤라(ADR-014) 여기를 운영자 알림 자리로 둔다. 알림 채널(메일·슬랙 등)은 미정이라 지금은 로그뿐이다(ROC-97).
- `error.message`·`details`·입력 내용·기업 ID는 남기지 않는다(개인 데이터 제외, AI가 쓴 문장이 로그에 그대로 남지 않게). `traceId`·`code`는 AI가 준 값이라 식별자 모양(`[A-Za-z0-9_.:-]` 128자 이하, code는 공통 code 모양)이 아니면 `(unrecognized)`로 남긴다(로그 주입 방지). `error`가 없으면 `code=null`이다. `attempts`는 작업 조회의 `attempts`, 없으면 `error.details.attempts`, 둘 다 없으면 `null`.

### 4. `POST /api/v1/intro-drafts` (기업만, `com.naeilmarket.rocket.introdraft`)
요청:
| 필드 | 필수 | 규칙 |
|---|---|---|
| `name` | 필수 | 문자열, 앞뒤 공백 제거 |
| `categoryId` | 필수 | 정수, 존재하는 세부 카테고리(depth 3) |
| `price` | 필수 | 원 단위 정수, 100 이상 |
| `unitLabel` | 필수 | 문자열, 앞뒤 공백 제거 |
| `keyFeatures` | 필수 | 문자열(ADR-033), 앞뒤 공백 제거 |
| `description` | 선택 | 기업이 이미 쓴 설명(FR-016 "기업이 입력한 상품 설명"). 공백뿐이면 없음 |
| `keywords` | 선택 | 문자열 목록. 앞뒤 공백 제거·빈 값 제거 뒤 10개 이하 |
| `totalAmount` | 선택 | JSON 숫자. 있을 때만 수정본 저장과 같은 규칙(0 초과, 소수 둘째 자리, 99999999.99 이하) |
- `companyDescription`은 받지 않는다(ADR-033). 보내도 다른 알 수 없는 필드처럼 무시한다.
- **검사는 수정본 저장과 같은 규칙·순서·코드·문구다**: 필수 누락 400 `REQUIRED_FIELD_MISSING`(`details.fields`, 순서 name·categoryId·price·unitLabel·keyFeatures) → 정수·전체 중량 형식 400 `INVALID_INPUT`(틀린 항목 모두) → 가격 400 `INVALID_TEST_PRICE` → 키워드 400 `TOO_MANY_KEYWORDS` → 없는·세부 아닌 카테고리 400 `INVALID_INPUT`(fields categoryId). 두 곳이 같은 규칙을 쓰도록 상수·검사 함수를 `productdraft/service/ProductInputRules`로 꺼냈다(수정본 저장 동작은 그대로).
- 본문이 없으면 모든 필수값이 빠진 것으로 본다. 본문이 JSON이 아니거나 `keywords`를 문자열 목록으로 읽을 수 없으면 공통 400 `INVALID_INPUT`이다. `keywords`에 숫자 항목이 섞이면 Jackson이 문자열로 바꿔 받는다(`["a", 1]` → `["a", "1"]`). 수정본 저장도 같다(두 API 테스트로 확인).
- AI 호출: `AiServerClient.submit("/intro-drafts", 본문, requestId)`. 본문(camelCase):
  `{ name, categoryName, price, unitLabel, keyFeatures, description, keywords, totalAmount, amountUnit }`
  - `categoryName`은 세부 카테고리 이름(카테고리 ID는 보내지 않음, §6).
  - `description`은 없으면 `null`, `keywords`는 정리한 목록(없으면 `[]`).
  - `totalAmount`는 뒤쪽 0을 뺀 숫자(600.50 → `600.5`), 없으면 `null`. `amountUnit`은 `totalAmount`가 있을 때만 카테고리의 단위(`g`·`ml`), 아니면 `null`.
- 순서: 입력 검사(400) → 저장소 자리 예약(429) → AI 접수 → 저장. AI 접수 오류는 클라이언트가 바꾼 그대로 전달한다(400 등 전달 오류, 503 `AI_BUDGET_EXCEEDED`·`AI_UNAVAILABLE`, 504 `AI_TIMEOUT`). 실패하면 작업을 만들지 않는다.
- 성공: 저장소에 `type = "intro_draft"`로 넣고 202 `{ jobId, type: "intro_draft", status, statusUrl: "/api/v1/ai-jobs/{jobId}" }`. `status`는 AI가 준 값(보통 `CREATED`).
- 중복 요청 방지는 하지 않는다(ADR-043 결정 4는 인사이트만). 초안·결과는 DB에 저장하지 않는다(ADR-007). 금지어가 든 초안을 backend가 다시 만들게 하지 않는다(ADR-014). 결과의 `productCheck`는 AI가 준 그대로 보낸다.

## 고려한 대안
- **AI jobId를 그대로 응답**: 구현은 가장 단순하지만 1차 분석(여러 AI 작업 묶음)을 표현할 수 없고, AI 서버의 ID 형식이 브라우저 계약이 된다. backend jobId로 감쌌다.
- **백그라운드 폴링(스케줄러가 진행 중 작업을 AI에서 주기적으로 받아 옴)**: 화면이 이미 2초마다 조회하므로 같은 일을 두 번 한다. 보는 사람이 없는 작업까지 AI를 부르고, 스레드·실패 처리·재기동이 늘어난다. 조회 때 당겨 오면 AI 호출 수가 화면 폴링 수와 같고 요청의 requestId를 그대로 넘길 수 있다. 단점: 화면이 조회하지 않으면 FAILED 알림 로그가 남지 않는다(아래 확인 필요).
- **가득 차면 가장 오래된 작업을 내쫓기**: 다른 기업이 아직 보고 있는 결과가 조용히 사라져 404가 되고, LLM 비용을 쓴 결과를 버린다. 새 요청을 429로 거절하면 원인이 분명하고 잠시 뒤 다시 시도하면 된다.
- **Redis·DB에 작업 저장**: ADR-043(제안)이 Redis를 쓰지 않기로 했고 ADR-007이 AI 결과를 DB에 두지 않는다.
- **만료 정리 스케줄러**: 조회·생성 때 정리해도 상한이 지켜지고 스레드가 늘지 않는다.

## 영향
- 바뀌는 것: `aijob`·`introdraft` 패키지 신설, `ErrorCode.JOB_NOT_FOUND`(404) 추가, `productdraft/service/ProductInputRules` 신설(수정본 저장은 이 클래스를 쓰도록 옮김, 동작 동일), `application.properties`에 `rocket.ai.job-ttl`·`rocket.ai.job-max-entries`. 테스트 지원 `FakeAiServer.reset()`, `FakeAiServerApiTestSupport`.
- 수정해야 할 문서: 백엔드 API 명세서 §6·§12, AI 서버 API 명세서 §5(아래 확인 필요 1·7), `2026-10-29-confluence-spec-gaps.md`에 반영했다.
- 후속: ROC-89(ai 설명 초안 입력 계약), ROC-186(인사이트 접수·중복 방지만 더함), ROC-195, ROC-97(알림 채널), frontend(202 → `statusUrl` 폴링, `TOO_MANY_REQUESTS`·`JOB_NOT_FOUND` 안내).

## 확인 필요
1. **AI 입력 계약**(ROC-89 박태정과 맞출 것): 명세서 §5의 `companyDescription` 대신 `keyFeatures`·`description`·`totalAmount`/`amountUnit`을 보낸다. ai가 다른 이름·모양을 쓰면 이 본문을 고친다. ai가 모르는 필드를 거절(400)하면 접수가 400으로 실패한다.
2. **`description`을 AI 입력에 넣을지**: ADR-033이 "상품 정보와 keyFeatures"로 바꾸면서 기업이 이미 쓴 설명을 넣을지는 정하지 않았다. 지금은 있으면 보내고 없으면 `null`이다.
3. **TTL 1시간·1000개는 제안값**(ADR-043 미정). 결과 하나가 AI 응답 상한(1MiB)까지 커질 수 있어 최악이면 약 1GB다. 설명 초안 결과는 몇 KB라 실제로는 훨씬 작지만, 1차 분석·인사이트 결과 크기와 실제 사용량을 보고 다시 정한다.
4. **운영자 알림 채널**: 지금은 WARN 로그뿐이다(ROC-97). 화면이 조회하지 않은 FAILED 작업은 로그도 남지 않는다. 알림이 반드시 필요하면 백그라운드 확인을 다시 검토한다.
   - 조회가 AI에서 FAILED를 받았는데 그 사이 다른 요청이 항목을 지우면(AI 404 처리·만료 정리) 교체가 실패해 WARN이 빠진다.
5. **금지어 초안 표시 방식**: AIR-004(금지어가 든 초안을 보이지 않음)와 ADR-014(재생성하지 않음, 결과에 `productCheck`로 표시)가 다르다. 지금은 AI 결과를 그대로 준다. AI와 backend(`content-check/banned-terms.txt`)의 금지어 목록을 하나로 맞출지도 정해야 한다.
6. **ROC-186은 이 저장소·조회를 그대로 쓰고** 인사이트 접수와 중복 요청 방지(ADR-043 결정 4)만 더하면 된다. `AiJobService.create(companyId, "insight", () -> aiServerClient.submit("/insights", …))`.
7. **명세서 §6·§12 갱신 필요**: `companyDescription` 삭제와 `keyFeatures`·`description`·`totalAmount` 추가, 오류 코드 `INVALID_INPUT`·`INVALID_TEST_PRICE`·`TOO_MANY_KEYWORDS`·`TOO_MANY_REQUESTS`(429)·`JOB_NOT_FOUND`·`AI_TIMEOUT`(504), 응답 `traceId` null 포함·`result`/`error`가 null일 수 있음.
8. **상한이 기업 구분 없이 전체 1000개다**: 한 기업이 요청을 몰아 보내 상한을 채우면 최대 1시간(보관 기간) 동안 모든 기업이 429 `TOO_MANY_REQUESTS`를 받는다. 기업별 상한이나 요청 속도 제한이 필요한가?
9. **설명 초안 입력에 길이 상한이 없다**: `name`·`keyFeatures`·`description`·`keywords` 각 항목의 길이를 제한하지 않아(수정본 저장과 같음, ROC-172) 큰 본문이 LLM으로 그대로 가고 비용이 늘 수 있다. 항목별 길이 상한이 필요한가?
