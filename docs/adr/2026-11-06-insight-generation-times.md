# 인사이트 생성 시각·다시 만들 수 있는 시각: 작업 조회 응답 최상위 `generatedAt`·`regenerableAt`

- 상태: 확정 (저장소 결정. 필드 위치는 공통 ADR-037 제안과 다르므로 팀 확인 필요)
- 날짜: 2026-11-06
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-221(이 작업), ROC-222(FE 다시 만들기 버튼·생성 시각 표시), ROC-203(같은 날 재사용), 공통 ADR-053·ADR-037(제안), [2026-11-05-insight-result-reuse.md](2026-11-05-insight-result-reuse.md)

## 배경
AI 인사이트 회의에서 다음을 정했다.
- 인사이트는 상품당 하루 한 번만 만든다.
- 자정(KST)이 지나면 다시 만들 수 있다. 자동으로 만들지 않고 사용자가 눌러야 만든다.
- 화면에 생성 시각을 표시한다.

ROC-221에서 확인한 지금 상태는 다음과 같다.
- **하루 한 번, 자정 뒤 새로 만들기**: ROC-203에 이미 있다. 같은 기업·상품·기간을 같은 날(KST, 접수 시각 기준) 다시 접수하면 저장된 결과를 202 `COMPLETED`로 주고, 자정이 지나면 새로 만든다. 테스트도 있다(`nextKstDayCreatesNewJob`, `requestedDateFollowsSubmissionTime`). 자동 생성은 없다(조회할 때만 갱신, 스케줄러 없음).
- **생성 시각**: 응답에 없었다. AI 결과에도 없고, 프론트는 공통 ADR-037 제안대로 `result.generatedAt`을 선택 필드로 읽는다.
- **다시 만들 수 있는 시각**: 응답에 없었다. 화면은 다시 만들기 버튼을 언제 켤지 알 수 없었다.

## 결정
1. **작업 조회 응답(`GET /api/v1/ai-jobs/{jobId}`) 최상위에 두 필드를 더한다.** 완료한 인사이트(`type: insight`, `COMPLETED`)에만 넣고, 그 밖(진행 중·실패·다른 종류)은 키를 뺀다.
   - `generatedAt`: 생성 시각. backend가 그 작업의 `COMPLETED`를 처음 본 시각이다(ISO 8601 UTC). DB `aiInsight.completedAt`과 같은 값이라 서버 메모리에서 사라진 뒤에도 같다.
   - `regenerableAt`: 같은 기간을 새로 만들 수 있는 시각. 접수일(KST) 다음 날 00:00 KST(ISO 8601 UTC). 재사용 기준(접수일)과 같은 날짜로 계산한다. 이미 지났으면 지금 새로 만들 수 있다.
2. **같은 날 재사용 202 응답에도 `regenerableAt`을 더한다.** 새로 접수(`CREATED`)하거나 진행 중 작업을 돌려줄 때는 키를 뺀다.
3. **AI 결과 JSON(`result`)은 고치지 않는다.** ADR-037은 `result.generatedAt`을 제안했지만, backend는 AI 결과를 그대로 전달한다(ADR-053 저장도 원본 그대로). 사용자가 이 위치를 골랐다.
4. 내부: 메모리 보관소가 작업이 `COMPLETED`가 된 시각을 기억한다(`StoredAiJob.completedAt`). DB 저장은 이 값을 `completedAt`으로 쓴다(전에는 저장하는 순간의 시각). 날짜 계산은 `KstDateRange.nextKstMidnight`.

## 고려한 대안
- **`result` 안에 `generatedAt`을 덧붙인다**(ADR-037 제안 위치): 프론트 코드를 안 바꿔도 되지만, backend가 AI 결과를 고치게 되고 결과 원본과 전달값이 달라진다.
- **`canRegenerate`(불리언)만 준다**: 응답을 받은 시점의 값이라 화면을 켜 둔 채 자정이 지나면 틀린다. 시각을 주면 화면이 스스로 비교할 수 있다.
- **생성 시각을 접수 시각(`createdAt`)으로**: `createdAt`은 이미 응답에 있고, 생성이 끝난 시각과 몇십 초 다르다. 리포트 푸터의 "생성"은 끝난 시각이 맞다.

## 영향
- 바뀌는 것: `AiJobResponse`, `InsightAcceptedResponse`, `StoredAiJob`(+`completedAt`), `AiJobStore`, `InsightResultHandler`, `InsightService`, `KstDateRange`, README, spec-gaps.
- 응답에 키를 더하기만 해서 기존 화면은 깨지지 않는다.
- 테스트(`InsightResultReuseApiTests`): 완료 조회의 두 시각(메모리·DB 같음), 진행 중·새 접수에는 없음, 23:50 접수·00:10 완료면 `regenerableAt`이 이미 지난 자정, 다른 종류 작업에는 없음, 재사용 202의 `regenerableAt`.
- TC 시나리오 없음: ROC-221 — 완료한 인사이트는 생성 시각과 다시 만들 수 있는 시각을 보여 준다.
- 프론트(ROC-222): `result.generatedAt` 대신 `job.generatedAt`을 읽고, `regenerableAt`이 지나기 전에는 다시 만들기 버튼을 끈다. 같은 날 재사용 202(`COMPLETED`, `result` 없음)를 받으면 2초를 기다리지 않고 바로 작업 조회를 해야 한다. 지금 코드는 그 2초 동안 "리포트를 만들지 못했어요"를 보일 수 있다.
- 수정해야 할 문서(다른 사람 문서라 목록만): 백엔드 API 명세서 §11(202 `regenerableAt`)·§12(`generatedAt`·`regenerableAt`), 공통 ADR-037(생성 시각 위치), 공통 ADR-053(다시 만들기 시각).

## 확인 필요
- 공통 ADR-037의 `result.generatedAt` 제안과 위치가 다르다. 팀이 `result` 안으로 정하면 바꾼다.
- 같은 날 강제 재생성은 여전히 없다(ADR-053 미정 그대로).
