# 상품 설명 초안 생성 접수(`POST /intro-drafts`): 수정본 저장과 같은 입력 검사, 카테고리 이름으로 AI 접수, 인사이트와 같은 작업 보관·조회

- 상태: 확정(AI 입력 계약·`description` 포함 여부·입력 길이 상한은 미정, 아래 「확인 필요」)
- 날짜: 2026-11-04
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-196(이 작업), ROC-186(인사이트 접수·작업 조회·메모리 보관소, 이 작업이 그대로 씀)·ROC-89(ai 설명 초안 에이전트, 미구현)·ROC-97(운영자 알림), Confluence 백엔드 API 명세서 §6 `POST /intro-drafts`·§12 `GET /ai-jobs/{jobId}`(3440715, 초안) · AI 서버 API 명세서 §5(3440724, 초안) · 공통 ADR-007(AI 결과 DB 저장 안 함)·ADR-013(202 + 작업 조회)·ADR-014(재시도 없음·3번 실패 알림)·ADR-033(제안: companyDescription 삭제, keyFeatures)·ADR-043(제안: 작업 상태는 backend 메모리), [2026-11-04-insight-jobs.md](2026-11-04-insight-jobs.md)(작업 보관·조회), `2026-11-04-ai-server-client.md`, `2026-10-29-product-draft-api.md`, `2026-11-03-revision-key-features.md`, `2026-11-03-product-total-amount.md`

## 배경
상품 등록 화면은 기업이 입력한 상품 정보로 소비자용 소개문 초안을 AI에 만들게 한다(FR-016). 명세서 §6은 `POST /intro-drafts`를 202로 접수하고 결과를 작업 조회(§12 `GET /ai-jobs/{jobId}`)로 돌려주며 초안은 저장하지 않는다고 한다. 작업 보관·조회는 인사이트(ROC-186)가 먼저 만들었으므로([2026-11-04-insight-jobs.md](2026-11-04-insight-jobs.md)) 이 작업은 접수 쪽만 정한다.

문서 내용:
- §6: 202 `{ jobId, type: "intro_draft", status: "CREATED", statusUrl: "/api/v1/ai-jobs/{jobId}" }`, 결과 `{ description, productCheck: { result, hits }, unknownNumbers, traceId }`. "백엔드는 categoryId를 카테고리 이름으로 바꿔 AI 서버의 `POST /ai/v1/intro-drafts`를 부르고, 결과를 그대로 돌려줍니다." 오류 400 `REQUIRED_FIELD_MISSING`, 503 `AI_UNAVAILABLE`·`AI_BUDGET_EXCEEDED`.
- AI §5: 요청 `{ name, categoryName, price, unitLabel, companyDescription, keywords }`. 단 ADR-033(제안)이 `companyDescription`을 없애고 "설명 초안 입력은 상품 정보와 keyFeatures"로 바꿨다. ai 쪽 설명 초안(ROC-89)은 아직 구현 전이다.
- ADR-014: backend는 재시도하지 않고, 금지어가 든 초안을 다시 만들지 않으며, 3번 실패한 작업은 backend가 운영자 알림을 남긴다.

## 결정

### 1. 작업 보관·조회는 인사이트와 같다
- 보관소(`ai/job/store/AiJobStore`, 접수 기준 TTL·상한 `rocket.ai.jobs.*`), 작업 조회(`GET /api/v1/ai-jobs/{jobId}`, `ai/job/service/AiJobService`), 운영자 알림(`AiJobFailureNotifier`)은 [2026-11-04-insight-jobs.md](2026-11-04-insight-jobs.md)를 따른다. 이 작업은 새 저장소·조회를 만들지 않는다.
- `jobId`는 AI 서버가 접수 응답으로 준 값이다(인사이트와 같음). 경로에 쓸 수 없는 모양(`[A-Za-z0-9_-]{1,64}`가 아님)이거나 이미 보관 중인 jobId면 보관하지 않고 503 `AI_UNAVAILABLE`이다(덮어쓰면 다른 기업의 작업이 바뀔 수 있다).
- 진행 중 작업만으로 보관소가 꽉 차면(`hasRoom()`이 `false`) **AI를 부르기 전에** 인사이트와 같은 503 `AI_UNAVAILABLE`("AI 요청이 많아 지금은 접수할 수 없습니다. 잠시 후 다시 시도해 주세요.")이다. 두 접수가 같은 문구를 쓰도록 메시지 상수를 `AiJobStore.CAPACITY_MESSAGE`로 옮겼다(인사이트 동작은 그대로).
- **중복 방지 키**: 설명 초안은 중복 요청을 막지 않는다(ADR-043 결정 4는 인사이트만). 보관소의 `add`는 중복 방지 키를 받으므로 작업마다 다른 값 `"intro_draft:" + jobId`를 준다. `null`을 넣지 않은 이유: `AiJobStore` Javadoc이 이 키를 "같은 기업·상품·기간을 가리키는 키"로만 설명하고 `null` 허용을 적지 않았다. 지금 `findActive`는 인자 쪽에서 `equals`를 불러 `null`이 문제없지만, 비교 방향이 바뀌면 `NullPointerException`이 난다. jobId 기반 키는 다른 작업·인사이트 키(`기업|상품|from|to`)와 겹치지 않아 `findActive`에 걸리지 않고, 기업·상품 ID가 들어 있지 않다.
- **접수 응답부터 `FAILED`면** 그 자리에서 운영자 알림(`AiJobFailureNotifier`)을 한 번 보낸다. 작업 조회는 끝난 작업에 AI를 다시 부르지 않으므로(알림은 진행 중 → FAILED로 바뀔 때만 감) 여기서 보내지 않으면 알림이 빠진다. 인사이트 접수에는 이 처리가 없다. 접수 응답에는 `traceId`·오류 code·시도 횟수가 없어 비워 보낸다. 알림이 실패해도 접수 응답은 준다(작업 조회와 같다).

### 2. 요청과 입력 검사 (`com.naeilmarket.rocket.introdraft`)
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

### 3. AI 호출과 응답
- 순서: 기업 확인 → 입력 검사(400) → 보관소 자리(503) → AI 접수 → 보관 → 202. 인사이트 접수와 같은 순서다.
- AI 호출: `AiServerClient.submit("/intro-drafts", 본문, requestId)`. 본문(camelCase): `{ name, categoryName, price, unitLabel, keyFeatures, description, keywords, totalAmount, amountUnit }`
  - `categoryName`은 세부 카테고리 이름(카테고리 ID는 보내지 않음, §6).
  - `description`은 없으면 `null`, `keywords`는 정리한 목록(없으면 `[]`).
  - `totalAmount`는 뒤쪽 0을 뺀 숫자(600.50 → `600.5`), 없으면 `null`. `amountUnit`은 `totalAmount`가 있을 때만 카테고리의 단위(`g`·`ml`), 아니면 `null`.
- AI 접수 오류는 클라이언트가 바꾼 그대로 전달한다(400 등 전달 오류, 503 `AI_BUDGET_EXCEEDED`·`AI_UNAVAILABLE`, 504 `AI_TIMEOUT`). 실패하면 작업을 보관하지 않는다.
- 성공: 202 `{ jobId, type: "intro_draft", status, statusUrl: "/api/v1/ai-jobs/{jobId}" }`(`IntroDraftAcceptedResponse`, 인사이트 접수 응답과 같은 모양). `status`는 AI가 준 값(보통 `CREATED`).
- 초안·결과는 DB에 저장하지 않는다(ADR-007). 금지어가 든 초안을 backend가 다시 만들게 하지 않는다(ADR-014). 결과의 `productCheck`는 작업 조회가 AI가 준 그대로 보낸다.

## 고려한 대안
- **backend 자체 jobId(`job_` + 20자)·별도 메모리 저장소(`aijob` 패키지)**: 이 작업에서 처음 구현했으나, 같은 `GET /ai-jobs/{jobId}`와 보관소를 ROC-186이 먼저 develop에 병합해 겹쳤다. 엔드포인트·보관소가 둘이면 매핑이 겹치고 규칙(TTL 기준·상한 동작·응답의 `null` 필드)이 갈리므로 철회하고 186 구현을 쓴다.
- **중복 방지 키에 `null`**: 지금 코드로는 동작하지만 보관소 Javadoc이 허용을 적지 않아 고르지 않았다(위).
- **인사이트 접수 응답(`InsightAcceptedResponse`) 재사용**: 모양은 같지만 그 Javadoc이 `type`을 "늘 insight"로 정해 두어 같은 모양의 `IntroDraftAcceptedResponse`를 따로 두었다.

## 영향
- 바뀌는 것: `introdraft` 패키지(접수 API), `productdraft/service/ProductInputRules`(수정본 저장과 공용), `AiJobStore.CAPACITY_MESSAGE`(인사이트 접수의 같은 문구를 옮김). 작업 보관·조회 코드는 바뀌지 않는다.
- 수정해야 할 문서: 백엔드 API 명세서 §6, AI 서버 API 명세서 §5(아래 확인 필요 1·6). `2026-10-29-confluence-spec-gaps.md`에 반영했다.
- 후속: ROC-89(ai 설명 초안 입력 계약), frontend(202 → `statusUrl` 폴링, 503 상한 거절 안내).

## 확인 필요
1. **AI 입력 계약**(ROC-89 박태정과 맞출 것): 명세서 §5의 `companyDescription` 대신 `keyFeatures`·`description`·`totalAmount`/`amountUnit`을 보낸다. ai가 다른 이름·모양을 쓰면 이 본문을 고친다. ai가 모르는 필드를 거절(400)하면 접수가 400으로 실패한다.
2. **`description`을 AI 입력에 넣을지**: ADR-033이 "상품 정보와 keyFeatures"로 바꾸면서 기업이 이미 쓴 설명을 넣을지는 정하지 않았다. 지금은 있으면 보내고 없으면 `null`이다.
3. **보관소 상한을 설명 초안과 인사이트가 함께 쓴다**: 상한(`rocket.ai.jobs.max-entries`)이 기능·기업 구분 없이 하나라, 한 기업이 설명 초안을 몰아 보내 진행 중 작업으로 채우면 끝날 때까지 모든 기업의 설명 초안·인사이트 접수가 503을 받는다. 기능별·기업별 상한이나 요청 속도 제한이 필요한가?
4. **설명 초안 입력에 길이 상한이 없다**: `name`·`keyFeatures`·`description`·`keywords` 각 항목의 길이를 제한하지 않아(수정본 저장과 같음, ROC-172) 큰 본문이 LLM으로 그대로 가고 비용이 늘 수 있다. 항목별 길이 상한이 필요한가?
5. **금지어 초안 표시 방식**: AIR-004(금지어가 든 초안을 보이지 않음)와 ADR-014(재생성하지 않음, 결과에 `productCheck`로 표시)가 다르다. 지금은 AI 결과를 그대로 준다. AI와 backend(`content-check/banned-terms.txt`)의 금지어 목록을 하나로 맞출지도 정해야 한다.
6. **명세서 §6 갱신 필요**: `companyDescription` 삭제와 `keyFeatures`·`description`·`totalAmount` 추가, 오류 코드 `INVALID_INPUT`·`INVALID_TEST_PRICE`·`TOO_MANY_KEYWORDS`·503 `AI_UNAVAILABLE`(보관소 상한)·`AI_TIMEOUT`(504).
