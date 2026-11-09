# 인사이트 생성 기록 목록·상세 API와 작업 조회 `insightId`

- 상태: 확정 (저장소 결정. 경로·필드 이름은 FE 제안을 따랐고, 오늘 생성 가능 여부와 기록 ID 위치는 FE 제안과 다르므로 팀 확인 필요)
- 날짜: 2026-11-09
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-230(이 작업), FE ROC-229(생성 기록 화면)·ROC-222(서버 기준 생성 가능 여부)·ROC-63, BE ROC-203·ROC-221, 공통 ADR-053·ADR-043, [2026-11-05-insight-result-reuse.md](2026-11-05-insight-result-reuse.md), [2026-11-06-insight-generation-times.md](2026-11-06-insight-generation-times.md)

## 배경
AI 인사이트 화면이 생성 기록을 보여 주도록 바뀌었다(FE ROC-229).
- 탭에 들어오거나 상품·기간을 바꾸면 그 상품·고른 기간의 저장된 리포트 목록을 불러와 최신 리포트를 보인다.
- 드롭다운으로 지난 리포트를 고른다.
- 오늘 만든 리포트가 있으면 '새로 만들기'를 끈다.
- 탭에 들어갈 때 생성 요청(POST)을 보내지 않는다.

backend는 완료 결과를 `aiInsight`에 추가만 하고 지우지 않지만(ROC-203), 화면이 저장된 결과를 읽는 API는 없었다.

## 결정
1. **목록**: `GET /api/v1/company/products/{productId}/insights?from=YYYY-MM-DD&to=YYYY-MM-DD`
   - 200 `{ from, to, items: [{ id, generatedAt, traceId? }], canCreateToday, regenerableAt? }`.
   - 기간은 접수와 같은 규칙으로 정규화한다(생략하면 운영 기간). 정규화한 `from`·`to`와 **같은** 행만 준다. 접수의 재사용 키와 같다.
   - `items`는 최신순(완료 시각, 같으면 id 내림차순). 기록이 없으면 빈 배열. 실패한 생성은 저장하지 않으므로 없다.
   - `id`는 `aiInsight.id`(uuid). `generatedAt`은 완료 시각(`aiInsight.completedAt`)이라 작업 조회의 `generatedAt`과 같다(ROC-221).
   - 응답에 정규화한 `from`·`to`를 싣는다. 생략했을 때 화면이 어느 기간을 본 것인지 알 수 있다.
2. **오늘 생성 가능 여부**: 목록 응답에 `canCreateToday`(불리언)와 `regenerableAt`을 싣는다.
   - 기준은 접수의 재사용과 같다. 오늘(KST, 접수일)의 행이 있으면 `canCreateToday: false`이고 `regenerableAt`은 다음 KST 자정이다.
   - 없으면 `canCreateToday: true`이고 `regenerableAt` 키를 뺀다.
   - FE 제안의 `nextAvailableAt` 대신 ROC-221에서 정한 `regenerableAt`을 쓴다. 같은 뜻의 이름을 둘로 만들지 않는다.
   - `canCreateToday`만으로는 화면을 켜 둔 채 자정이 지나면 틀리므로(ROC-221 대안 검토) 시각을 함께 준다.
3. **상세**: `GET /api/v1/company/products/{productId}/insights/{insightId}`
   - 200 본문은 저장된 결과 JSON 그대로다. 작업 조회 응답의 `result`와 같은 모양이다.
   - 토큰의 기업과 경로의 상품이 모두 맞는 행만 준다. 아니면 404 `NOT_FOUND`(공통). 다른 상품의 기록이 있는지 알리지 않는다.
   - `insightId` 형식이 틀리면 400 `INVALID_INPUT`(경로의 다른 UUID와 같다).
4. **작업 조회 `insightId`**: `GET /ai-jobs/{jobId}` 응답 **최상위**에 저장된 기록 ID `insightId`를 싣는다.
   - 완료한 인사이트가 DB에 저장됐을 때만 싣는다. 저장 전·저장 실패·DB 오류면 키를 빼고 응답은 그대로 준다.
   - FE 제안은 `result` 안이었지만, ROC-221과 같이 AI 결과(`result`)는 고치지 않는다(ADR-053 저장도 원본 그대로).
   - 완료를 처음 본 조회가 저장한 뒤 응답을 만들므로 보통 첫 `COMPLETED` 응답부터 있다.
5. **권한**: 접수와 같다. 기업 아님 403 `FORBIDDEN` → 상품 없음 404 `PRODUCT_NOT_FOUND` → 다른 기업·기존 상품 403 `FORBIDDEN_COMPANY` → (목록) 기간 400 `INVALID_RANGE`. 고유 조회자 0명이어도 `NO_DATA`로 거절하지 않는다(기록을 읽을 뿐이다).
6. **페이지네이션 없음**: 같은 키는 하루에 한 행이라 한 기간의 행 수는 그 기간의 날 수를 넘지 않는다. 공통 규칙(`cursor`·`size`)은 쓰지 않고 한 번에 준다.
7. 두 API는 AI 서버를 부르지 않고 DB만 읽는다.

## 고려한 대안
- **상세 응답에 `{ id, generatedAt, traceId, result }`로 감싸기**: 목록에 이미 있는 값이고, FE는 작업 조회의 `result`와 같은 모양을 기대한다.
- **`result.insightId`**(FE 제안 위치): backend가 AI 결과를 고치게 된다. ROC-221의 `generatedAt`과 같은 이유로 최상위에 둔다.
- **목록을 기간 무관 상품 전체로**: 화면은 고른 기간의 기록만 보이고, 다른 기간 결과가 섞이면 같은 기간 비교가 안 된다.

## 영향
- 바뀌는 것: `InsightController`(GET 2개), `InsightHistoryService`(새), `InsightHistoryResponse`(새), `AiInsightRepository`(조회 3개), `AiInsightSummary`(새), `AiJobResponse`(+`insightId`), `AiJobService.view`, `AiJobProgressHandler.archivedId`, `InsightResultHandler`, README, spec-gaps.
- DB 스키마 변경 없음(V10 `aiInsight`의 `id`·`aiInsight_productId_idx` 그대로).
- 작업 조회 응답에 키를 더하기만 해서 기존 화면은 깨지지 않는다.
- 테스트(`InsightHistoryApiTests`): 같은 기간만 최신순(다른 기간·다른 상품·다른 기업 제외), 오늘 기록이 있으면 `canCreateToday: false`·`regenerableAt`, 자정 뒤 다시 `true`, 빈 목록·조회자 0명, 기간 생략·오류, 목록·상세 권한, 상세 결과 원본, 완료 조회 `insightId` → 목록·상세 연결(메모리에서 사라진 뒤에도 같음), 실패한 생성은 목록·`insightId` 없음.
- 프론트(ROC-229·222): 목록 `canCreateToday`·`regenerableAt`으로 새로 만들기 버튼을 켜고 끈다(브라우저 시각 대신). 새로 만든 리포트는 작업 조회의 `insightId`로 목록과 맞춘다(`result.insightId`가 아님).
- 수정해야 할 문서(다른 사람 문서라 목록만): 백엔드 API 명세서 §11(목록·상세 추가), §12(`insightId`).

## 확인 필요
- `canCreateToday`·`regenerableAt` 이름과 `insightId` 위치가 FE 제안과 다르다. FE가 제안 이름을 원하면 맞춘다.
- 진행 중인 생성(`CREATED`·`RUNNING`)은 목록에 없다. 화면이 진행 중 작업을 보이려면 접수 응답의 `jobId`를 계속 조회해야 한다.
