# AI 서버 호출 클라이언트: 서비스 토큰(Bearer)·requestId 전달·재시도 없음·오류 변환(AI_UNAVAILABLE 503, AI_TIMEOUT 504)

- 상태: 확정(서비스 인증 방식·시간 상한 값·`AI_TIMEOUT` 이름은 미정, 아래 「확인 필요」)
- 날짜: 2026-11-04
- 범위: backend
- 결정한 사람: 문주현
- 관련: Jira ROC-185(이 작업), ROC-186(인사이트 접수·작업 조회, 이 클라이언트를 쓰는 쪽)·ROC-187(AI 입력용 집계 변환, push/pull 미정), Rocket-Boyzz/infra#22(`AI_BASE_URL`·`AI_SERVICE_TOKEN` 값은 infra가 넣음), Confluence AI 서버 API 명세서 §3(3440724, 초안) · 공통 ADR-001(AI는 backend만 호출)·ADR-011(오류 형식·AI 오류 전달)·ADR-013(202 + 작업 조회)·ADR-014(재시도는 AI 서버가 최초 포함 3번, backend는 안 함)·ADR-018(비밀 값은 환경변수)·ADR-019(requestId를 `X-Request-Id`로 전달)·ADR-034(제안: `AI_BASE_URL`, `AI_SERVICE_TOKEN`), ai 저장소 develop(a2e71cc) `app/main.py`·`app/jobs.py`, `2026-10-29-oauth-social-login.md`(같은 RestClient·JDK HttpClient 방식), `2026-10-29-confluence-spec-gaps.md`

## 배경
backend는 AI 서버(`/ai/v1`, 내부망)를 부르는 유일한 곳이다(ADR-001). 인사이트(ROC-186·187)를 비롯해 앞으로 AI 호출이 늘어나므로, 호출 방법(주소·인증·requestId·시간 상한·오류 변환)을 한 곳에 두는 범용 클라이언트가 먼저 필요하다.

문서와 ai 구현은 다음과 같다.
- 명세서 §3(초안): Base `/ai/v1`, JSON camelCase, 인증은 `Authorization: Bearer {serviceToken}` **예시**(방식 미정), backend가 만든 `requestId`를 `X-Request-Id`로 전달, 비동기는 202 `{ jobId, type, status: "CREATED" }`, 작업 조회 `GET /jobs/{jobId}`는 항상 200 `{ jobId, type, status, traceId, result?, error? }`(진행 중에는 `attempts`가 있을 수 있음), 작업이 없거나 만료면 404 `JOB_NOT_FOUND`. 오류는 `{ "error": { code, message, requestId, details } }`.
- ai develop(a2e71cc): `POST /ai/v1/insights`(본문 `{productId, from, to, unit}`)가 202 `{jobId, type, status}`를, `GET /ai/v1/jobs/{job_id}`가 작업을 돌려준다. 작업의 `error`는 `{code, message, details}`다. **서비스 토큰을 검증하는 코드는 아직 없다**(요청의 `Authorization`을 보지 않는다).
- backend: `RequestIdFilter`가 요청마다 `req_` + 16진수 12자를 만들어 MDC·응답 헤더·오류 응답에 쓴다. MDC는 요청 스레드에서만 채워진다.

## 결정

### 1. 위치와 구성 (`com.naeilmarket.rocket.ai.client`)
| 클래스 | 역할 |
|---|---|
| `AiServerClient` | `submit(path, body, requestId)` → `AiJobAccepted`, `getJob(jobId, requestId)` → `AiJob`. 호출 종류와 무관한 범용 클라이언트 |
| `AiProperties` | `rocket.ai.*` 설정(record) |
| `AiJobAccepted`·`AiJob`·`AiJobError`·`AiJobStatus` | 접수·작업 응답. `AiJob.result`는 원본 JSON 노드(`tools.jackson.databind.JsonNode`) 그대로 |
| `common/error/ForwardedErrorException` | AI의 오류를 상태·code·message·details 그대로 담는 예외 |

- 인사이트 전용 메서드는 만들지 않았다. 입력 형식(push/pull)은 ROC-186·187이 정한다. 그쪽이 `submit("/insights", 본문, requestId)`를 부르면 된다.
- **호출 전 권한 확인은 부르는 쪽 책임이다**(`Ownership`으로 자사 상품인지 확인, README 「권한」). 클라이언트는 권한을 알지 못한다. AI 서버에는 상품 ID 같은 식별자만 넘긴다.
- 컨트롤러·엔드포인트는 만들지 않았다(ROC-186).
- HTTP는 Spring `RestClient` + `JdkClientHttpRequestFactory`(JDK HttpClient)다. 소셜 로그인 제공자 클라이언트와 같은 방식이고 새 의존성은 없다. 리다이렉트는 따라가지 않고 HTTP/1.1로 고정한다(내부망 평문 HTTP).

### 2. 설정과 기본값 (`application.properties`, `.env.example`)
| 설정 | 환경변수 | 기본값 | 비고 |
|---|---|---|---|
| `rocket.ai.base-url` | `AI_BASE_URL` | 빈 값 | 서버 주소만 쓴다(`http://ai.internal:8000`). `/ai/v1`은 코드가 붙인다. 앞뒤 공백과 끝의 `/`는 지운다. 값이 있는데 http(s) 절대 주소가 아니면 기동하지 않는다. **경로가 `/ai/v1`로 끝나면 기동하지 않는다**(`/gateway` 같은 프록시 접두 경로는 허용). **userinfo(`user:pw@`)·query·fragment가 있으면 기동하지 않는다.** 이 오류 메시지에는 주소 원문을 넣지 않는다(자격증명이 로그에 남지 않게). userinfo를 거부하므로 설정 객체 `toString`에도 남지 않는다 |
| `rocket.ai.service-token` | `AI_SERVICE_TOKEN` | 빈 값 | 공백·제어 문자가 있으면 기동하지 않는다(오류 메시지에 값은 넣지 않음) |
| `rocket.ai.connect-timeout` | | `3s` | 0 이하면 기동하지 않는다 |
| `rocket.ai.read-timeout` | | `5s` | 요청을 보낸 뒤 응답 헤더·본문을 모두 받기까지의 상한. 0 이하면 기동하지 않는다 |

- **주소와 토큰이 비어 있어도 서버는 기동한다.** 주소가 비어 있으면 AI를 부르는 순간에만 연결을 시도하지 않고 503 `AI_UNAVAILABLE`로 실패한다(WARN 로그). 토큰이 비어 있으면 `Authorization` 헤더를 보내지 않는다(토큰 검증이 아직 없는 AI 서버·로컬 개발에서도 호출된다).
- 값은 infra가 배포 환경에 넣는다(infra#22). 코드·설정 파일에는 값을 쓰지 않는다(ADR-018).
- **`AI_BASE_URL`에 `/ai/v1`을 포함하지 않기로 한 것은 구현상 판단이다.** API 버전은 배포 설정이 아니라 클라이언트가 의존하는 계약이라 코드 상수(`AiServerClient.API_PREFIX`)로 두었다. infra가 `/ai/v1`까지 넣어 주면 경로가 `/ai/v1/ai/v1/...`이 되므로 infra#22에 이 규칙을 전달해야 한다.

### 3. 요청 모양
- 모든 요청: `X-Request-Id`, `Accept: application/json`. 토큰이 있으면 `Authorization: Bearer {토큰}`.
- 접수(POST): `Content-Type: application/json`, 본문은 camelCase JSON(날짜는 ISO 문자열). GET에는 본문이 없어 `Content-Type`을 보내지 않는다.
- **requestId는 인자로 받는다**(백그라운드 스레드에서는 요청 속성·MDC가 없다). null·빈 값이거나 헤더로 쓸 수 없는 값(`[A-Za-z0-9_.-]` 64자 초과·줄바꿈 등)이면 `RequestIdFilter.newRequestId()`(요청 필터와 같은 형식, 이번에 필터에서 꺼냄)로 새로 만들고 WARN 로그를 남긴다.
- **`path`와 `jobId`에 사용자 입력을 그대로 넣지 않는다**(`path`는 내부 상수 경로만, `jobId`는 접수 응답으로 받은 값만, Javadoc에 명시). 클라이언트도 호출 전에 검사해 어기면 `IllegalArgumentException`(호출 버그, 연결하지 않음)이다.
  - `path`: `/`로 시작하고 `?`·`#`·`..`가 없어야 한다.
  - `jobId`: `[A-Za-z0-9_-]{1,64}`만 허용한다(경로 조각으로 안전한 문자). 그래도 경로 한 칸으로 인코딩해서 보낸다.

### 4. 시간 상한 (연결 3초, 응답 5초)
- 연결 3초·응답 5초는 소셜 로그인 제공자 호출(`rocket.oauth.*`)과 같은 제안값이다. AI 접수는 `202`로 바로 끝나고 오래 걸리는 일은 작업 조회로 나뉘므로(ADR-013) 호출 하나는 짧게 잡는다.
- `read-timeout`은 요청 한 번 전체(헤더·본문)의 상한이다. 헤더가 늦은 경우는 JDK가 시간 초과 예외를 내고, 헤더는 왔는데 본문이 늦은 경우는 Spring이 응답을 취소해 일반 `IOException("closed")`가 난다. 그래서 **"시간 초과 예외이거나, 호출이 `read-timeout` 이상 걸렸고 연결 자체의 실패가 아닌 I/O 오류"**를 시간 초과로 본다. 연결 시간 초과(`HttpConnectTimeoutException`)와 연결 거부·주소 해석 실패·경로 없음·**TLS 오류(`SSLException`)**는 시간 초과가 아니라 연결 실패(503)다. 둘 다 로컬 가짜 서버로 확인했다. 연결 시간 초과·TLS 오류는 가짜로 만들 수 없어 판정 함수만 단위 테스트했다.
- **504와 503의 경계**: 연결 실패 계열이 아닌 I/O 오류(예: 연결 재설정)는 호출이 `read-timeout` 이상 걸린 뒤에 났으면 504, 그보다 빨리 났으면 503이다. 경과 시간은 한 번의 `exchange` 호출 전체를 재므로, JDK가 끊긴 GET을 자동으로 한 번 더 보낸 경우(5절)에는 두 번의 시간이 합쳐져 `read-timeout`을 넘길 수 있다. 이때도 504로 본다. 시간만으로 가르는 휴리스틱이라 "응답이 5초 넘게 걸린 뒤 끊김"을 504로 보는 것이 의도다.

### 5. 재시도하지 않는다
- ADR-014: 재시도는 AI 서버가 최초 포함 3번까지 하고 backend는 하지 않는다. backend가 접수 POST를 다시 보내면 AI 서버에 같은 작업이 둘 생기고 LLM 비용이 두 번 든다(접수 요청에 `Idempotency-Key` 같은 중복 방지 장치가 명세에 없다). 응답이 늦거나 끊겨도 AI 서버가 이미 접수했을 수 있어 다시 보내지 않는다.
- 작업 조회(GET)도 애플리케이션 차원에서 재시도하지 않는다. 화면이 2초마다 폴링하므로(api-convention) 다음 폴링이 재시도 역할을 한다.
- **JDK HttpClient의 한계**: 응답 바이트를 하나도 받지 못하고 연결이 끊긴 **멱등 요청(GET)은 JDK가 내부에서 한 번 더 보낸다**(가짜 서버로 확인). 읽기 전용이라 해가 없고 막을 방법이 JVM 전역 시스템 속성뿐이라(소셜 로그인 클라이언트에도 영향) 그대로 둔다. 접수 POST는 다시 보내지 않는 것을 테스트로 확인했다.

### 6. 오류 변환
| AI 서버 응답·상황 | backend 응답 | 예외 |
|---|---|---|
| 공통 오류 형식(`{"error":{code,message,details}}`)의 4xx·5xx (400 `INVALID_RANGE`, 404 `JOB_NOT_FOUND`, 503 `AI_BUDGET_EXCEEDED`, 500 `INTERNAL_ERROR` 등) | AI의 HTTP 상태·`code`·`message`·`details` 그대로. `requestId`는 backend 요청의 값 | `ForwardedErrorException` |
| **401·403**(서비스 간 인증 실패, 본문 형식과 무관) | **503 `AI_UNAVAILABLE`** (원래 상태·code는 서버 WARN 로그에만) | `BusinessException(AI_UNAVAILABLE)` |
| 연결 실패(연결 거부·끊김·주소 해석 실패·연결 시간 초과), 주소 미설정 | 503 `AI_UNAVAILABLE` | 〃 |
| 형식을 알 수 없는 응답(JSON 아님, JSON 객체 아님, `error`·`code` 없음 또는 식별자 모양이 아님, 2xx인데 `jobId`·`type`·모르는 `status`, **작업 조회 응답의 `jobId`가 요청한 `jobId`와 다름**, 3xx(리다이렉트는 따라가지 않고 `Authorization`은 다른 경로로 가지 않는다), 1MiB 초과) | 503 `AI_UNAVAILABLE` | 〃 |
| 응답 시간 초과(`read-timeout`) | 504 `AI_TIMEOUT` | `BusinessException(AI_TIMEOUT)` |

- 새 `ErrorCode`는 `AI_UNAVAILABLE`(503, "AI 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.")과 `AI_TIMEOUT`(504, "AI 서버 응답이 늦어지고 있습니다. 잠시 후 다시 시도해 주세요.")다. 공통 코드 뒤에 두었다. `ErrorCode.fromStatus(503·504)`가 이 코드를 돌려주게 되지만, 쓰는 곳(`GlobalExceptionHandler`)은 4xx만 보므로 동작은 달라지지 않는다.
- **AI의 401·403을 503으로 바꾸는 이유**: 서비스 간 인증 실패는 사용자 로그인 문제가 아닌데 그대로 전달하면 프론트가 "로그인이 필요합니다"로 해석해 사용자를 로그아웃·재로그인시킨다. 공통 ADR-011이 401에 "서비스 간 인증 실패"를 넣어 두었지만, 브라우저에 보이는 401은 사용자 토큰 문제로 한정한다. 운영자가 원인을 찾을 수 있게 WARN 로그에 `status`·`code`·`requestId`를 남긴다.
- AI의 `AI_UNAVAILABLE`(LLM 3번 실패, 공통 오류 형식의 503)은 위 첫 줄이라 AI의 message·details(`traceId`, `attempts`)가 그대로 나간다. backend가 만든 `AI_UNAVAILABLE`과 code는 같고 message가 다르다.
- `ForwardedErrorException`을 새로 만든 이유: `BusinessException`은 backend가 정한 `ErrorCode`(enum)만 실을 수 있어 `JOB_NOT_FOUND`·`AI_BUDGET_EXCEEDED`처럼 AI가 정하는 code를 그대로 실을 수 없다. 기존 `BusinessException`·`ErrorCode` 사용처는 바뀌지 않는다. 안전장치: 상태는 4xx·5xx만, `code`는 `[A-Z][A-Z0-9_]{0,63}`만 받고, 아니면 형식 이상으로 처리한다. 로그에는 상태·`code`·`requestId`만 남기고 AI가 쓴 `message`·`details`는 남기지 않는다.
- **`message`·`details` 제한**(`AiErrorLimits`): AI가 쓴 값이 그대로 브라우저로 나가므로 크기·모양을 줄인다.
  - `message`: 코드 포인트 기준 500자까지(서로게이트 쌍을 자르지 않는다). 없거나 비면 기본 문구("AI 서버에서 오류가 발생했습니다.").
  - `details`: 직렬화(compact JSON) 8192바이트를 넘거나 중첩 깊이(객체·배열 한 단계, `details` 자신이 1)가 5를 넘으면 `traceId`(문자열 128자 이하)·`attempts`(정수)만 남긴 객체로 줄인다. 둘 다 없으면 빈 객체. 객체가 아니면(`null`·배열·문자열·없음) 빈 객체.
  - **`AiJobError`(FAILED 작업의 `error`)에도 같은 제한 함수를 적용한다**(판단: 클라이언트 한 곳에서 거르면 부르는 쪽이 빠뜨릴 수 없다). 그래도 값 자체는 AI가 쓴 것이므로 부르는 쪽(ROC-186·187)이 화면에 보낼 때 어떤 필드를 노출할지 정한다.
- 로그: 전달한 오류는 4xx·5xx 모두 **WARN 한 줄**(`code=… status=… requestId=…`)이다. 상대 서버가 정한 오류를 전달하는 것이라 이 서버의 장애가 아니다. backend가 만든 `AI_UNAVAILABLE`·`AI_TIMEOUT`도 클라이언트가 원인을 이미 WARN으로 남겼으므로 `GlobalExceptionHandler`가 ERROR 스택 대신 WARN 한 줄(`code=… status=… requestId=…`)만 남긴다. 그 밖의 5xx(`INTERNAL_ERROR`·`UPLOAD_FAILED` 등)는 그대로 ERROR와 스택이다. 변환한 오류는 클라이언트가 WARN으로 `operation`·`requestId`·원인 클래스 이름을 남긴다. 예외에는 원인(요청 URL이 든 라이브러리 예외)을 붙이지 않는다. 백그라운드 스레드에서는 MDC가 없어 로그 메시지에 `requestId`를 직접 넣는다.
- 작업이 `FAILED`로 끝난 것(작업 조회 200의 `error`)은 HTTP 오류가 아니다. `AiJob.error`(`code`·`message`·`details`, 위 제한 적용)로 돌려주고 브라우저에 어떻게 보일지는 ROC-187이 정한다.
- AI가 접수에서 돌려주는 400 `INVALID_INPUT`(내부 필드명·영어 메시지가 든 `details.fields`)은 backend가 AI에 보낸 요청이 잘못된 것, 즉 backend 요청 버그다. 지금은 그대로 전달하지만 사용자에게 보일 오류로 적절한지는 ROC-186에서 정한다(확인 필요).

### 7. 응답 파싱
- 응답에 모르는 필드가 있어도 무시한다(JSON 트리에서 필요한 필드만 읽는다).
- `status`는 `CREATED`·`RUNNING`·`COMPLETED`·`FAILED`만 받는다. **모르는 값은 `FAILED`나 원문 유지가 아니라 형식 이상(503 `AI_UNAVAILABLE`)으로 처리한다**(판단). 모르는 상태를 진행 중이나 실패로 추측하면 화면이 영원히 폴링하거나 잘못된 오류를 보인다. 클라이언트와 AI 서버 계약이 어긋난 것이므로 서버 로그(WARN)로 드러내는 편이 낫다.
- `attempts`는 정수면 읽고 없으면 `null`이다. `result`는 없거나 JSON `null`이면 `null`, 있으면 원본 노드다. `FAILED`인데 `error`가 없으면 `AiJob.error`는 `null`이다(합성하지 않음).
- `AiJob.toString`은 `result` 내용을 찍지 않는다(분석 결과가 로그에 통째로 남지 않게).

### 8. 서비스 토큰: 정적 Bearer 토큰을 환경변수로
- 명세서 §3의 예시(`Authorization: Bearer {serviceToken}`)를 따랐다. 이유: (a) 내부망의 backend → AI 한 방향 호출이라 서버 간 정적 비밀이면 충분하다, (b) 명세서가 이미 이 헤더를 예로 들었고 ADR-034가 `AI_SERVICE_TOKEN`을 제안했다, (c) mTLS·서명 JWT는 인증서 발급·키 회전·시계 동기 등 인프라 준비가 필요해 지금 일정(2026-11-20)에 비해 과하다.
- **방식은 확정이 아니다**(명세서가 "미정"). AI 서버에는 검증 코드가 아직 없어 이 토큰이 실제로 검사되는지는 확인되지 않았다.
- 토큰 값은 로그·예외 메시지·`toString`에 남기지 않는다. 설정 객체 `toString`은 `(set)`/`(none)`만 보이고, 잘못된 토큰 값의 오류 메시지에도 값을 넣지 않는다. 테스트(`AiServerClientTests.tokenNeverAppearsInLogsOrExceptions`)가 실패 5가지에서 확인한다.

## 고려한 대안
- **`BusinessException`에 문자열 code 생성자 추가**: 기존 사용처가 `getErrorCode()`를 enum으로 쓰는 곳(상태·로그)을 모두 손봐야 해서 고르지 않았다. 별도 예외로 분리해 기존 코드 변경을 막았다.
- **AI의 401·403을 그대로 전달**: 사용자 로그인 만료로 오해되어 고르지 않았다(위).
- **재시도 추가**(접수 POST 포함 또는 GET만): 접수 POST는 중복 작업 위험이 있고, GET은 폴링이 대신한다. ADR-014로 backend 재시도는 하지 않는다.
- **모르는 `status`를 `UNKNOWN` enum 값이나 `FAILED`로**: 호출하는 쪽이 모든 분기에서 다뤄야 하고 추측이 섞인다. 형식 이상(503)으로 일관되게 처리했다.
- **`AI_BASE_URL`에 `/ai/v1` 포함**: 배포 설정이 API 버전에 묶여 버전 변경 때 코드와 배포 값을 함께 고쳐야 해서 고르지 않았다.
- **MockRestServiceServer로 테스트**: 연결 실패·응답 시간 초과·연결 끊김·재시도 여부를 실제 소켓으로 볼 수 없어 JDK `HttpServer`로 만든 로컬 가짜 AI 서버(`FakeAiServer`)를 썼다. 새 의존성이 없다.
- **WebClient·Apache HttpClient**: 새 의존성이 필요하고 소셜 로그인 클라이언트와 방식이 갈라져 고르지 않았다.

## 영향
- 바뀌는 것: `ai/client` 패키지 신설(`AiErrorLimits` 포함), `ErrorCode`에 `AI_UNAVAILABLE`·`AI_TIMEOUT` 추가, `ForwardedErrorException`·`GlobalExceptionHandler`의 해당 처리, `RequestIdFilter.newRequestId()`(동작 변화 없음), `application.properties`·`.env.example`에 `AI_BASE_URL`·`AI_SERVICE_TOKEN`·`rocket.ai.*`.
- 수정해야 할 문서: 백엔드 API 명세서·AI 서버 API 명세서의 오류 코드 표(`AI_UNAVAILABLE` 503 backend 변환 사유, `AI_TIMEOUT` 504), 서비스 간 인증 방식(§3), 공통 ADR-034. 이 저장소의 `2026-10-29-confluence-spec-gaps.md`에 반영했다.
- 후속: ROC-186·187(이 클라이언트 사용), infra#22(`AI_BASE_URL`·`AI_SERVICE_TOKEN` 값, `AI_BASE_URL`에 `/ai/v1`을 넣지 않는 규칙), ai(서비스 토큰 검증 구현, 아래).

## 확인 필요
- **서비스 간 인증 방식 확정**: Bearer 정적 토큰으로 갈지(명세서 예시), 다른 방식인지. 확정되면 ADR-034와 명세서 §3을 고치고, ai 서버에 검증을 구현해야 한다(지금 없음). 토큰 회전 방법도 정해야 한다.
- **시간 상한 값**: 연결 3초·응답 5초는 제안값이다. AI 서버의 실제 응답 시간(특히 접수·작업 조회 응답)을 보고 조정한다.
- **AI의 400 `INVALID_INPUT` 처리**: 사용자 입력 오류가 아니라 backend 요청 버그이므로 ROC-186에서 사용자 오류(예: backend 자체 400·500)로 바꿀지 정한다. 지금은 AI의 `code`·`details`를 제한만 걸어 그대로 전달한다. **해결(ROC-186)**: 인사이트 접수에서는 500 `INTERNAL_ERROR`로 바꾸고 AI 원문은 ERROR 로그에만 남긴다(`2026-11-04-insight-jobs.md`).
- **`AI_TIMEOUT` 코드 이름**: 명세서에 504 코드 이름이 없어 제안한 이름이다(api-convention의 504 "처리 시간 초과"). 이름이 정해지면 `ErrorCode`와 프론트 분기를 맞춘다.
- **`statusUrl`·`attempts` 필드 차이**: 명세서 초안과 ai 구현(a2e71cc)의 접수·작업 조회 응답 필드가 다를 수 있다(ai 구현의 접수 응답은 `jobId`·`type`·`status`뿐, 작업 조회는 `attempts`를 주지 않음). 클라이언트는 `statusUrl`을 읽지 않고(작업 조회 경로는 항상 `jobId`로 만든다) `attempts`는 있으면 읽고 없으면 `null`로 둔다. ai·명세서 담당이 필드 목록을 확정해야 한다.
- infra#22에 `AI_BASE_URL`의 모양(서버 주소만, `/ai/v1` 없음)을 전달했는지.
