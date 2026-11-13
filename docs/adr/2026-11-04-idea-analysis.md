# 1차 아이디어 분석 접수(`POST /idea-analyses`)와 네이버 트렌드 조회: AI `WAITING` → 작업 조회 때 backend가 네이버를 조회해 `naver-results`로 이어 감

- 상태: 확정(ai#72 미병합 계약·대기 시간·기간·호출 한도 등은 미정, 아래 「확인 필요」). 데이터랩 호출 방식 변경(ROC-226, 2026-11-06): 키가 네이버 API Hub(네이버 클라우드) 키라 주소를 `https://naverapihub.apigw.ntruss.com`, 경로를 `/shopping/v1/category/...`, 헤더를 `X-NCP-APIGW-API-KEY-ID`·`X-NCP-APIGW-API-KEY`로 바꿨다(옛 개발자센터 방식은 같은 키로 401 errorCode 024). 요청·응답 본문은 같다
- 날짜: 2026-11-04
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-195(이 작업), ai PR #72(`feat/ROC-88-idea-graph`, 아직 OPEN, 사용자가 이 계약을 기준으로 정함)·ROC-86·87·88(분류·요소 분해·트렌드 해석), Confluence 백엔드 API 명세서 §6 `POST /idea-analyses`·§12 `GET /ai-jobs/{jobId}`(3440715, 초안) · 공통 ADR-014(재시도는 AI 서버, 네이버 실패는 항목별 failed)·ADR-025(검색광고 키 이름·월간 검색 수)·ADR-027(연령 구간)·ADR-034(환경변수 목록, 제안)·ADR-035(가격 통계 100g당)·ADR-043(작업은 backend 메모리), [2026-11-04-insight-jobs.md](2026-11-04-insight-jobs.md)(작업 보관·조회, 조회할 때만 갱신), [2026-11-04-intro-draft.md](2026-11-04-intro-draft.md)(접수 순서 선례), [2026-11-04-ai-server-client.md](2026-11-04-ai-server-client.md), [2026-11-03-category-price-stats.md](2026-11-03-category-price-stats.md), [2026-10-29-oauth-social-login.md](2026-10-29-oauth-social-login.md)(같은 RestClient·JDK HttpClient 방식)

## 배경
기업은 상품 한 줄 소개로 1차 아이디어 분석(카테고리 분류·요소 분해·네이버 트렌드 해석·가격 참고)을 받는다(명세서 §6). ai#72는 이 흐름을 그래프 하나로 잇되, **네이버 조회는 backend가 한다**: AI가 분류·요소 분해를 끝내면 작업을 `WAITING`으로 멈추고 1차 결과를 `result`에 둔다. backend가 네이버 쇼핑인사이트·검색광고를 조회해 `POST /ai/v1/idea-analyses/{jobId}/naver-results`로 보내면 AI가 트렌드 해석을 이어 가 `COMPLETED`가 된다.

ai#72 계약(사본·`app/trends/schemas.py`로 확인):
- 접수 `POST /ai/v1/idea-analyses` `{ oneLiner(≤200), categories[{ id, path[], naverCategoryCode }] }` → 202 `{ jobId, type: "idea_analysis", status: "CREATED" }`. 카테고리가 비었거나 id·코드가 겹치면 400 `INVALID_INPUT`.
- `WAITING`의 `result`: `{ category{ id, path, naverCategoryCode, confidence, needsConfirmation }, elements[{ term, type, fromWord, alternatives, compoundCandidates[{ product, terms }] }], elementSource, keywords, combinations, attempts }`, `expiresAt`(기본 30분). `elements: []`면 기다리지 않고 바로 `COMPLETED`.
- `naver-results` → 202(`status: "RUNNING"`), 404 `JOB_NOT_FOUND`, 409 `JOB_NOT_WAITING`·`JOB_EXPIRED`, 400 `INVALID_INPUT`·`INVALID_RANGE`(작업은 `WAITING` 그대로). 네이버 결과가 모두 `failed`여도 AI는 고정 문장(template)으로 `COMPLETED`한다.
- 완료 `result` = 1차 결과 6개 키 + `trend`. 실패 code는 `WAIT_EXPIRED`·`AI_UNAVAILABLE`·`CATEGORY_UNMAPPED`·`INTERNAL_ERROR`.

## 결정

### 사용자 결정 (2026-11-04)
1. ai 계약은 #72 기준이다.
2. 데이터랩 키는 `NAVER_DATALAB_CLIENT_ID`·`NAVER_DATALAB_CLIENT_SECRET`(소셜 로그인 `NAVER_CLIENT_*`와 분리). 검색광고 키는 ADR-025 그대로 `NAVER_SEARCHAD_CUSTOMER_ID`·`NAVER_SEARCHAD_API_KEY`·`NAVER_SEARCHAD_SECRET_KEY`.
3. 검색광고 월간 검색 수를 넣는다. 키가 없으면 `searchVolume: []`.
4. 네이버가 모든 키워드에서 실패해도 작업을 실패시키지 않는다. 항목별 `failed`로 넘기고 흐름을 계속한다(ADR-014·025). `TREND_API_FAILED`는 쓰지 않는다.

### 1. 위치와 구성
| 클래스 | 역할 |
|---|---|
| `ideaanalysis/controller/IdeaAnalysisController` | `POST /api/v1/idea-analyses`(202) |
| `ideaanalysis/service/IdeaAnalysisService` | 확인 순서, 카테고리 목록, AI 접수, 보관, 한 줄 소개 기록 |
| `ideaanalysis/service/IdeaAnalysisProgressHandler` | 작업 조회 때 후처리: `WAITING`이면 네이버 단계 시작, `COMPLETED` 결과에 `oneLiner`·`priceStats` 붙임 |
| `ideaanalysis/service/NaverResultsCollector`·`NaverResults` | 1차 결과로 네이버를 조회해 `naver-results` 본문을 만듦 |
| `ideaanalysis/service/IdeaAnalysisRecords` | 작업별 메모리 기록(한 줄 소개·네이버 단계 상태·다시 보낼 본문) |
| `ideaanalysis/service/IdeaAnalysisProperties` | `rocket.idea-analysis.*`(스레드풀) |
| `naver/NaverDatalabClient`·`NaverSearchAdClient`·`NaverProperties`·`NaverPeriod` 등 | 네이버 호출(`rocket.naver.*`) |
| `ai/job/service/AiJobProgressHandler` | 작업 종류별 갱신 전후 확장점(새로 둠) |
| `ai/client/AiServerClient.sendToJob` | `POST /ai/v1{resource}/{jobId}{action}`(새로 둠) |

### 2. 접수 `POST /api/v1/idea-analyses`
- 기업만(`Ownership.requireCompany`, 경로 규칙 `/idea-analyses/**`). 요청 `{ oneLiner }`.
- 순서: 기업 확인 → 한 줄 소개 → 보낼 카테고리 → 보관소 자리(`hasRoom`, 503) → AI 접수 → jobId 모양 검사 → `add(jobId, "idea_analysis", companyId, "idea_analysis:" + jobId, status)` → 한 줄 소개 기록 → 202 `{ jobId, type: "idea_analysis", status, statusUrl }`. 설명 초안과 같은 순서다. 중복 요청은 막지 않는다. 접수 응답부터 `FAILED`면 운영자 알림을 한 번 보낸다(설명 초안과 같음).
- 한 줄 소개: 없거나 공백뿐(본문 없음 포함) 400 **`ONE_LINER_REQUIRED`**("한 줄 소개를 입력해 주세요.", 새 `ErrorCode`, AI와 같은 이름·문구). 앞뒤 공백을 지운 뒤 **200자(코드 포인트) 초과** 400 `INVALID_INPUT`(`details.fields` oneLiner). AI 상한과 같다. AI에는 지운 값을 보낸다.
- AI로 보내는 `categories`: **depth 3이고 `naverCategoryCode`가 null·공백이 아닌 카테고리 전부**, ID 순서, `path`는 [대, 중, 소] 이름. `isOpen`으로 거르지 않는다(수정본 저장도 depth만 본다). 부모가 없거나 depth가 맞지 않는 행, 앞 카테고리와 코드가 겹치는 행은 뺀다(판단: AI가 겹치는 목록을 400으로 거절하므로 접수 전체가 실패하지 않게 첫 행만 남기고 WARN). **보낼 카테고리가 하나도 없으면 AI를 부르지 않고 503 `AI_UNAVAILABLE`, ERROR 로그**(운영 데이터 설정 문제).
- AI 접수의 400 `INVALID_INPUT`은 backend 요청 버그라 500 `INTERNAL_ERROR`로 바꾸고 AI 원문은 ERROR 로그에만 남긴다(인사이트와 같다). 그 밖의 AI 오류는 그대로 전달하고 보관하지 않는다.

### 3. AI 상태 `WAITING`과 브라우저 응답
- `AiJobStatus`에 `WAITING`을 더했다. 클라이언트는 모르는 상태를 503으로 보므로 꼭 필요하다. `StoredAiJob.isActive`에 넣어 진행 중으로 본다(조회 때 갱신, 상한 정리에서 지우지 않음).
- 보관소는 `WAITING`의 `result`를 보관하지 않는다(`apply`가 `COMPLETED`일 때만 결과를 둔다). 1차 결과는 그 조회의 AI 응답으로만 네이버 단계에 넘긴다.
- **브라우저 응답(`AiJobResponse`)은 `WAITING`을 `RUNNING`으로 보이고 `result`를 싣지 않는다.** 명세서 §12의 상태는 4개뿐이고 MVP 화면에 대기 상태가 없다.
- 인사이트·설명 초안은 동작이 바뀌지 않는다(기존 테스트 그대로 통과).

### 4. 네이버 단계: 작업 조회 때만, 전용 스레드풀
- `AiJobService.refresh`에 **작업 종류별 확장점 `AiJobProgressHandler`**를 두었다(`beforeStore`·`afterStore`). 핸들러가 없는 종류는 동작이 그대로이고, 핸들러 오류는 ERROR 로그만 남기고 조회 응답을 막지 않는다. 스케줄러는 없다(insight-jobs 사용자 결정 1).
- `afterStore`에서 AI가 `WAITING`이고 네이버 단계를 시작하지 않았으면, **전용 스레드풀**(`rocket.idea-analysis.worker-threads=2`, 대기열 `worker-queue-capacity=50`, 꽉 차면 거절)에 "네이버 조회 → `naver-results` 제출"을 맡기고 조회 요청은 바로 돌아간다. 스레드풀은 Spring `Executor` 빈으로 내지 않는다(Executor 빈이 생기면 Spring Boot 기본 작업 실행기가 꺼진다).
- **한 번만**: 작업별 단계 `NOT_STARTED → IN_PROGRESS → SUBMITTED`를 `compareAndSet`으로 바꿔 같은 작업의 동시 조회가 단계를 두 번 시작하지 않는다(동시 6조회 테스트). 스레드풀이 거절하면 `NOT_STARTED`로 되돌리고 WARN, 다음 조회 때 다시 한다.
- **기록은 접수 때만 만든다.** 조회는 있는 기록만 쓰고, 기록이 없는 `WAITING`(지워진 뒤 늦게 온 조회 등)은 단계를 시작하지 않고 WARN을 한 번 남긴다. 지운 기록을 되살리면 네이버 단계를 한 번 더 하게 된다.
- **본문은 늘 만든다(단계별 격리)**: 요소 추이·성별·연령·합성어·검색광고 묶음마다 예외를 따로 잡아 그 단계의 항목만 `failed`(`HTTP_ERROR`, 검색광고는 그 묶음 `failed`, 성별·연령은 빈 목록)로 바꾼다. 만든 본문은 기록에 남겨 **다시 수집하지 않는다**(재제출은 네이버를 부르지 않는다).
- **제출 결과별 처리**
  | AI 응답 | 처리 |
  |---|---|
  | 202, 409 `JOB_NOT_WAITING` | `SUBMITTED`(이미 받았음) |
  | 409 `JOB_EXPIRED`, 404 `JOB_NOT_FOUND` | `SUBMITTED` + WARN. 다음 AI 조회가 `FAILED`(`WAIT_EXPIRED`)나 404를 가져와 작업을 끝낸다 |
  | 400(backend 요청 버그) | 같은 본문을 다시 보내지 않는다. **최소 본문을 바로 한 번** 보낸다(아래). 최소 본문도 400이면 `GAVE_UP`. 처음 400의 ERROR 로그는 한 번 |
  | 연결 실패·형식 이상(503 `AI_UNAVAILABLE`), 504 `AI_TIMEOUT`, 5xx, 그 밖의 AI 오류 | 실패를 세고 **4·8·16·32초** 뒤에 다시 보낸다(본문 재사용). **5번째 실패에서 `GAVE_UP`**. 다음 시도 시각 전의 조회는 아무것도 하지 않는다. 반복 로그는 처음만 WARN, 그다음은 DEBUG |
- **재시도 간격·상한(사용자·메인 결정 2026-11-05)**: 간격은 4초에서 두 배씩 늘리고 60초를 넘지 않는다(`IdeaAnalysisProgressHandler.retryDelay`). 실패 5번에서 그만두므로 실제로 쓰는 간격은 4·8·16·32초이고(합계 약 1분), 60초 상한은 횟수를 늘릴 때를 위한 값이다. 이유: 2초 폴링마다 다시 보내면 AI가 불안정할 때 같은 요청이 30분 동안 900번 가고 로그가 쌓인다. 1분 남짓 기다려도 안 되는 AI는 대기 시간(30분) 안에 회복되지 않을 가능성이 크다. 시간 초과(504)는 AI가 받았을 수도 있지만 다시 보내면 409 `JOB_NOT_WAITING`으로 끝난다.
- **최소 본문**: 같은 `period`, elements 그룹의 항목을 모두 `status: "failed"`·`errorCode: "HTTP_ERROR"`·빈 `weekly`/`gender`/`age`로, compound 그룹 없이, `searchVolume: []`. 네이버를 부르지 않는다. AI는 네이버 결과가 모두 실패한 것으로 보고 고정 문장(template)으로 `COMPLETED`한다. 이유: 400은 본문 모양이 계약과 어긋난 것이라 같은 본문은 몇 번을 보내도 400이다. 사용자가 30분 기다려 `WAIT_EXPIRED`를 보는 대신 트렌드 없는 결과라도 받게 한다. 가장 단순한 본문도 400이면 계약 자체가 어긋난 것이라 그만둔다.
- **반복하지 않는 오류(판단)**: 1차 결과에 쓸 요소가 없는 경우(`IllegalArgumentException`)는 같은 1차 결과로는 늘 같으므로 **바로 `GAVE_UP`**이다. elements 그룹은 항목이 1개 이상이어야 해 최소 본문도 만들 수 없다. 단계별 격리 밖의 예상하지 못한 수집 오류(코드 버그)는 같은 입력이면 다시 나므로 다시 수집하지 않고 **최소 본문을 한 번** 보낸다. 최소 본문도 만들 수 없으면 `GAVE_UP`.
- **`GAVE_UP`**: 작업당 한 번 ERROR 로그와 운영자 알림(`AiJobFailureNotifier`, `type: idea_analysis`, `code: NAVER_RESULTS_NOT_SUBMITTED`, `attempts`는 제출 실패 횟수)을 남긴다. 그 뒤 조회는 아무것도 하지 않고, AI 작업은 대기 시간이 지나 `WAIT_EXPIRED`로 끝난다. 그때 작업 조회가 `AI_JOB_FAILED` 알림을 한 번 더 남긴다(같은 작업에 알림 두 번).
- **어떤 예외(`Error` 포함)로 끝나도 `IN_PROGRESS`가 남지 않는다**: 처리하지 못한 예외는 `finally`에서 실패 한 번으로 세어 간격을 두고 다시 하거나 그만둔다.
- 스레드풀이 거절하면 시도 횟수를 늘리지 않고 `NOT_STARTED`로 되돌린다(다음 조회 때 바로 다시 한다).
- requestId: 단계를 시작시킨 조회 요청의 requestId를 네이버·AI 호출 로그(MDC)와 `X-Request-Id`에 쓴다.

### 5. 완료 결과에 `oneLiner`·`priceStats`를 붙임
- `beforeStore`가 `COMPLETED` 결과를 **보관소에 넣기 전에 한 번** 바꾼다: `oneLiner`(접수 때 기억한 값)와 `priceStats`(`CategoryPriceStatService`로 `result.category.id`의 가격 참고 통계, `CategoryPriceStatsResponse` 모양 그대로, ADR-035 100g당). 카테고리가 없거나 세부 카테고리가 아니거나 조회 오류면 `priceStats: null`이다.
- **보관할 때 한 번 붙이는 이유**: 보관소는 끝난 작업을 다시 바꾸지 않으므로 한 작업의 결과가 조회마다 달라지지 않고(일관성), 2초 폴링마다 DB 통계 계산을 다시 하지 않는다. 늘어나는 크기는 통계 한 개(필드 9개)라 작다. 통계는 완료 시점의 값이다(나중에 상품이 늘어도 그 결과는 그대로). 대안(응답 만들 때마다 붙이기)은 늘 최신 통계지만 같은 결과를 볼 때마다 값이 바뀔 수 있고 조회마다 DB를 부른다.
- 끝난(`COMPLETED`·`FAILED`) 작업의 기록은 바로 지운다.

### 6. 작업별 메모리 기록(`IdeaAnalysisRecords`)
- 한 줄 소개, 네이버 단계(`NOT_STARTED`·`IN_PROGRESS`·`SUBMITTED`·`GAVE_UP`), 만든 본문(최소 본문인지 포함), 제출 실패 횟수·다음 시도 시각을 `ConcurrentHashMap`에 둔다. **접수 때만 만든다.**
- 정리: (1) 끝난(`COMPLETED`·`FAILED`) 작업은 결과에 한 줄 소개를 붙인 뒤 바로 지운다. (2) AI가 작업을 모른다(404)며 작업 조회가 보관소에서 지우면 `AiJobProgressHandler.onRemoved`로 함께 지운다. (3) 보관 기간 경과·상한 정리로 보관소에서 사라진 작업은 **새 기록을 넣을 때** 보관소의 jobId 목록(`AiJobStore.jobIds()`)을 한 번 받아 비교하고, 접수 시각 + `rocket.ai.jobs.ttl`이 지난 기록도 함께 지운다. 그래서 (3)의 기록은 다음 접수까지 남을 수 있다(보관소에서 사라진 작업이라 조회되지 않는다). 서버 재시작 때 사라진다(보관소와 같다).
- 완료 결과를 볼 때 기록이 이미 없으면(같은 작업의 다른 조회가 먼저 완료를 보관하고 지움) 결과를 바꾸지 않는다. 그 결과는 보관소가 버리므로 가격 통계 DB를 부르지 않는다.
- 한 줄 소개·검색어는 로그에 남기지 않는다(개수·상태·code·requestId만).
- **운영 주의**: 검색광고 요청 주소의 쿼리에 검색어가 들어 있다. 운영 로그 설정에서 `org.springframework.web.client`(와 JDK HttpClient 로그)를 DEBUG로 켜지 않는다. 켜면 요청 주소가 로그에 남는다.

### 7. 네이버 호출(`naver` 패키지, RestClient + JDK HttpClient, 새 의존성 없음)
| 설정 | 환경변수 | 기본값 |
|---|---|---|
| `rocket.naver.datalab.base-url` | | `https://naverapihub.apigw.ntruss.com`(ROC-226에서 변경, 처음에는 `https://openapi.naver.com`) |
| `rocket.naver.datalab.client-id`·`client-secret` | `NAVER_DATALAB_CLIENT_ID`·`NAVER_DATALAB_CLIENT_SECRET` | 빈 값 |
| `rocket.naver.datalab.food-category-code` | | `50000006`(식품) |
| `rocket.naver.searchad.base-url` | | `https://api.searchad.naver.com` |
| `rocket.naver.searchad.customer-id`·`api-key`·`secret-key` | `NAVER_SEARCHAD_CUSTOMER_ID`·`NAVER_SEARCHAD_API_KEY`·`NAVER_SEARCHAD_SECRET_KEY` | 빈 값 |
| `rocket.naver.connect-timeout`·`read-timeout` | | `3s`·`5s` |
| `rocket.naver.trend-weeks` | | `8` |
- 키가 없어도 기동한다. 키 값은 로그·예외·`toString`에 남기지 않는다(`(set)`/`(none)`). 재시도하지 않는다. 리다이렉트를 따라가지 않는다(키 헤더가 다른 주소로 가지 않게). 주소는 http(s) 절대 주소만, userinfo·query·fragment가 있으면 기동하지 않는다.
- **기간**: Asia/Seoul 오늘 기준 **지난주 일요일**이 `endDate`, 그보다 `trend-weeks`주 앞 월요일이 `startDate`(8주 = 56일), `timeUnit: week`. 끝나지 않은 이번 주는 값이 덜 쌓여 넣지 않는다.
- **elements 그룹**(정확히 1개): `POST /shopping/v1/category/keywords`(ROC-226 전에는 `/v1/datalab/shopping/category/keywords`) `{ startDate, endDate, timeUnit, category: 식품코드, keyword: [{ name: term, param: [term] }, …최대 5] }`(헤더 `X-NCP-APIGW-API-KEY-ID`·`X-NCP-APIGW-API-KEY`, ROC-226 전에는 `X-Naver-Client-Id`·`X-Naver-Client-Secret`). 요소 순서·term 그대로, `queriedTerm = term`, `categoryName: "식품"`. `results[].data[{period, ratio}]`를 `weekly`로 쓰고(값 없는 주는 네이버가 빼므로 채우지 않음), 비었으면 `no_data`. **대체 낱말(alternatives)은 쓰지 않는다**(지수는 같은 요청 안에서만 비교할 수 있다).
- **성별·연령**: elements 항목 중 `type`이 `product`가 아니고 추이가 `ok`인 것만 `POST …/keyword/gender`·`/age` `{ startDate, endDate, timeUnit, category: 식품코드, keyword: term }`. `{period, group, ratio}` 그대로 쓰되 AI가 받는 값(f·m, 10~60)만 넘긴다(모르는 값이 섞이면 AI가 본문 전체를 거절한다). 이 조회가 실패하면 그 항목의 성별·연령은 빈 목록이다(항목 상태는 추이 기준, `errorCode`는 추이에만).
- **compound 그룹**(0~1개): 분류된 세부 카테고리(`result.category`)의 `naverCategoryCode`·이름(path 마지막). `productTerm`은 첫 `product` 요소의 term, 없으면 세부 카테고리 이름. `ingredient`·`form` 요소마다(최대 4) `compoundCandidates` 중 `product`가 `productTerm`인 후보의 `terms[0]`(없으면 첫 후보의 `terms[0]`)을 `queriedTerm`으로, `tried: [queriedTerm]`. 한 요청(`/category/keywords`)으로 조회하고 성별·연령은 없다. 항목이 없으면 그룹을 빼고, 카테고리 코드·이름이 없으면(또는 AI 상한 50자·20자를 넘으면) 그룹을 빼고 WARN.
- **검색광고** `GET /keywordstool?hintKeywords=a,b,…&showDetail=1`, 헤더 `X-Timestamp`(ms)·`X-API-KEY`·`X-Customer`·`X-Signature` = Base64(HMAC-SHA256(비밀키, `{timestamp}.GET./keywordstool`)). 대상은 (종류, 낱말)이 겹치지 않게 element(요소 term) → combination(`result.combinations`) → compound(합성어 `queriedTerm`) 순서 최대 20개, 힌트 5개씩 묶어 조회한다. **힌트는 공백·쉼표를 빼고, URI 변수로 엄격하게 인코딩한다**(`{`·`}`·`%`·`&` 등은 퍼센트 인코딩, `+`는 `%2B`, 힌트 사이 쉼표만 구분자). 주소를 만들다 실패하면 그 묶음의 `failed`다(수집 전체를 끝내지 않는다). **한글 음절·영문·숫자 밖의 문자가 남는 낱말(예: `{신상}`, `1+1`, `50%`)은 검색광고에 보내지 않고 `searchVolume`에서도 뺀다(판단)**: 조회하지 않은 값을 `no_data`로 보내면 "검색이 없다"로 해석되므로 항목을 넣지 않는다. 데이터랩 추이는 본문 JSON이라 그대로 조회한다. 공백을 빼고 대소문자를 무시해 같은 `relKeyword`가 있으면 `ok`(값은 정수 또는 `"< 10"` 그대로), 없으면 `no_data`, 그 묶음 요청이 실패하면 `failed`(검색 수에는 `errorCode`가 없다). 키 셋 중 하나라도 없으면 부르지 않고 `searchVolume: []`.
- **오류 → `errorCode`**(요청 하나가 실패하면 그 요청의 항목은 모두 같은 코드로 `failed`): 시간 초과(연결 시간 초과 포함) `TIMEOUT`, 401·403·키 미설정 `AUTH`, 429 `RATE_LIMITED`, 그 밖(5xx·형식 오류·연결 실패) `HTTP_ERROR`. 연결 시간 초과를 `TIMEOUT`에 넣은 것은 판단이다(AI 클라이언트는 연결 실패로 본다. 네이버 코드는 트렌드 해석의 참고라 나눌 필요가 작다).
- 요청은 한 작업 안에서 차례로 보낸다. 한 작업의 데이터랩 호출은 최대 1 + 2×(상품 종류 아닌 요소, 최대 5) + 1 = 12번, 검색광고는 최대 4번이다.

## 고려한 대안
- **#65의 두 작업 방식**(1차 분석 작업과 트렌드 해석 작업을 따로 접수): backend가 첫 작업 결과를 받아 두 번째 작업을 따로 접수하고 jobId 둘을 하나로 보여야 해 보관·조회가 복잡하다. 사용자가 #72(그래프 하나, `WAITING`)를 기준으로 정했다.
- **조회 스레드에서 동기로 네이버 호출**: 한 조회가 네이버 호출 최대 16번(각 최대 8초)을 기다려 브라우저 폴링(2초)이 수십 초 막히고 서블릿 스레드를 오래 잡는다. 같은 작업의 다음 폴링이 겹쳐 중복 호출도 막기 어렵다. 스레드풀에 맡기고 바로 돌려준다.
- **스케줄러로 WAITING 작업을 찾아 진행**: 조회할 때만 갱신한다는 결정(insight-jobs 사용자 결정 1)과 다르고, 보는 사람이 없는 작업도 네이버 한도를 쓴다. 조회가 끊기면 AI 대기 시간(30분)이 지나 `WAIT_EXPIRED`로 끝나는 것을 받아들인다.
- **`priceStats`를 응답 만들 때마다 붙임**: 위 5절.
- **브라우저에 `WAITING`을 그대로 노출**: 명세서 §12·프론트의 상태가 4개라 화면이 모르는 상태가 된다. `RUNNING`으로 보인다.
- **WebClient·별도 HTTP 라이브러리**: 새 의존성이 필요해 고르지 않았다.

## 영향
- 바뀌는 것: `ideaanalysis`·`naver` 패키지 신설, `AiJobStatus.WAITING`, `StoredAiJob.isActive`, `AiJobResponse`(WAITING → RUNNING), `AiJobService`(확장점 `beforeStore`·`afterStore`·`onRemoved`), `AiJobStore.jobIds()`, `AiServerClient.sendToJob`, `ErrorCode.ONE_LINER_REQUIRED`, `application.properties`(`rocket.naver.*`·`rocket.idea-analysis.*`), `.env.example`(키 5개). 테스트 지원: `FakeNaverServer`, `FakeAiServerConfiguration`이 네이버 주소·테스트 키를 넣음.
- 기존 테스트 변경: `AiServerClientTests`의 "모르는 status" 예시를 `WAITING`에서 `PAUSED`로 바꿨다(`WAITING`이 이제 아는 상태).
- 수정해야 할 문서: 백엔드 API 명세서 §6·§12(아래 확인 필요 8·12), 공통 ADR-025·034(키 이름), infra Secrets. `2026-10-29-confluence-spec-gaps.md`·README에 반영했다.
- 후속: frontend(1차 분석 화면 폴링·결과 필드), infra(키 5개), ai#72 병합 뒤 계약 재확인.

## 확인 필요
1. **ai#72가 아직 병합 전(OPEN)**이라 계약(상태 이름, `naver-results` 스키마, 오류 코드)이 바뀔 수 있다. 병합되면 사본과 다시 맞춘다.
2. **`WAITING` 대기 시간 30분**(ai 제안값 `IDEA_WAIT_TTL_SECONDS`). 조회가 끊기면 backend는 네이버를 부르지 않으므로 그 사이 화면이 폴링을 멈추면 작업이 `WAIT_EXPIRED`로 끝난다.
3. **대체 낱말(alternatives)을 쓰지 않는다**. 같은 요청 안에서만 지수를 비교할 수 있어 요소와 대체 낱말을 함께 넣으면 5개 상한을 나눠 써야 한다. 요소 값이 `no_data`일 때 대체 낱말로 다시 조회할지 정해야 한다.
4. **합성어 후보 선택 규칙**: 상품 종류 일치 후보의 `terms[0]`(ai는 요소 + 상품 term을 그대로 붙인 말을 맨 앞에 둔다. 예: 트러플봉지라면). 실제 검색이 많은 형태(트러플라면)를 고르려면 후보를 여러 개 조회하고 고르는 규칙이 필요하다(호출 수 증가).
5. **기간 8주·지난주 일요일 기준**(ai 트렌드 해석의 앞 4주·뒤 4주 비교 전제). 값이 정해지면 `rocket.naver.trend-weeks`만 바꾼다.
6. **식품 분야 코드 `50000006`**: 네이버 쇼핑 "식품" 대분류 코드로 알고 있으나 공식 분야 코드표로 확인 필요.
7. **네이버 호출 한도·비용**: 한 분석에 데이터랩 최대 12번·검색광고 최대 4번. 데이터랩 쇼핑인사이트 일일 한도(공개 문서 기준 1,000회/일로 알려져 있으나 확인 필요. 이 경우 하루 80여 건 분석이 상한), 검색광고 호출 한도를 확인하고 필요하면 성별·연령 조회를 줄이거나 결과 캐시를 둔다. 한도 초과(429)는 항목별 `RATE_LIMITED`로 흐름을 계속한다.
8. **백엔드 API 명세서 §6 갱신**: 결과의 `priceStats`(ADR-035 모양 = 카테고리 가격 통계 응답, 없으면 `null`), `category.needsConfirmation`·`confidence`, `trend` 모양(cards·facts·interpretation·combinations·textSource·limits·source·period·attempts), `TREND_API_FAILED` 미사용(네이버 실패는 항목별 failed), `oneLiner` 200자·`ONE_LINER_REQUIRED`, 결과에 `oneLiner`를 다시 붙임.
9. **ADR-025 키 이름 변경 반영**: 데이터랩 키를 `NAVER_DATALAB_CLIENT_*`로 분리했다. 공통 ADR-034(환경변수 목록)와 infra Secrets에 키 5개를 추가해야 한다.
10. **연령 6구간 그대로 전달**: 네이버 10·20·…·60(60대 이상) 구간을 그대로 AI에 보낸다. 소비자 연령대(ADR-027, 5구간)와 다르다. 화면에서 두 구간을 함께 보일 때 맞출지 정해야 한다.
11. **기업이 카테고리를 바꿔도 트렌드에 반영할 방법이 없다**: `naver-results` 본문에 카테고리 필드가 없고 AI는 분류 결과 카테고리로 해석한다. `needsConfirmation`인 분류를 기업이 고친 뒤 다시 조회하려면 계약 변경이 필요하다. 지금 compound 그룹은 AI가 분류한 카테고리로 조회한다.
12. **브라우저에 `WAITING`을 `RUNNING`으로 보인다**: 네이버 조회 중인 단계를 화면에 따로 알려야 하면 §12 상태 추가가 필요하다.
13. **재시도 간격·상한**: 일시 오류 4·8·16·32초, 5번째 실패에서 `GAVE_UP`(위 4절). 실제 AI 장애 시간을 보고 조정할 수 있다. `GAVE_UP` 뒤에도 AI 작업은 30분 대기 뒤 `WAIT_EXPIRED`로 끝나 같은 작업에 운영자 알림이 두 번 남는다.
14. **검색광고에 보내지 않는 낱말**: 한글 음절·영문·숫자 밖의 문자가 남는 낱말은 `searchVolume`에서 뺀다. 검색광고가 실제로 받는 문자 범위(예: 공백 외 특수문자)를 확인하면 규칙을 넓힐 수 있다.
