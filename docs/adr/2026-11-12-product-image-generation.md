# 대표 이미지 생성(`POST /product-image-generations`): 완료 저장은 작업 조회 훅에서 한 번만, 중복 접수는 기업 잠금, 정리는 행을 먼저 지운 뒤 파일

- 상태: 확정 (저장소 결정. 근거인 공통 ADR-072는 아직 제안, ai ADR은 확정)
- 날짜: 2026-11-12
- 범위: backend
- 결정한 사람: 문주현
- 관련
  - Jira: ROC-303(이 작업), ROC-300(계약 결정), ROC-302(ai), ROC-306(frontend), ROC-304(qa)
  - 공통 ADR: ADR-072(2026-11-12, 제안, 3판에서 하루 상한 수정), ADR-007·ADR-013·ADR-020
  - ai ADR: `docs/adr/2026-11-12-product-image-generation.md`(확정, ai #140), `docs/adr/2026-11-12-image-generation-daily-limit-counting.md`(ai #143)
  - backend ADR: [2026-10-29-product-image-upload.md](2026-10-29-product-image-upload.md), [2026-11-04-intro-draft.md](2026-11-04-intro-draft.md), [2026-11-04-insight-jobs.md](2026-11-04-insight-jobs.md)
  - PR: Rocket-Boyzz/backend#189

## 배경
대표 이미지 생성의 API·검사 순서·오류 코드·표·정리 조건은 공통 ADR-072와 ai ADR이 정했다. 구현하면서 그 문서에 없는 backend 내부 방식을 정해야 했다.
- 같은 작업을 두 조회가 동시에 완료 처리할 때 한 번만 저장하는 방법
- 두 번 눌렀을 때 횟수를 두 번 쓰지 않게 하는 방법
- AI 응답(이미지 base64)의 크기 상한
- 정리 작업과 수정본 저장이 겹칠 때의 순서

## 결정
1. **완료 처리 위치**: 작업 조회의 종류별 훅 `AiJobProgressHandler`(`ImageDraftResultHandler`, type `image_draft`)에서 한다. 스케줄러로 따로 확인하지 않는다(조회할 때만).
   - 처리 순서: 형식 재검사 → 저장 → 결과 변환.
   - 변환된 결과만 보관소(`AiJobStore`)에 넣는다. base64는 응답·보관소·로그 어디에도 남기지 않는다.
2. **같은 작업의 동시 완료 처리**: 다음 네 가지로 한 번만 저장한다.
   - 작업 ID로 고른 줄무늬 잠금 64개
   - 보관소에 반영되기 전의 처리 결과 기억(상한 256)
   - 잠금 안에서 보관소의 작업이 아직 진행 중인지 재확인
   - 생성 기록이 이미 `completed`면 다시 올리지 않고 저장된 이미지로 같은 결과를 만듦
3. **중복 접수**: 기업 단위 잠금 안에서 "판정 → AI 접수 → 기록 추가"를 한다.
   - 생성 기록(INSERT)은 AI 접수가 성공한 뒤에만 남긴다. 접수 오류·보관소 거절은 횟수를 쓰지 않는다.
   - 기록 INSERT가 실패하면 보관소의 작업을 지우고 원래 오류를 던진다.
4. **횟수 계산 세부**
   - 그룹 횟수는 (`companyId`, `generationGroupId`)가 둘 다 같은 기록만 센다. 다른 기업이 같은 uuid를 써도 서로 영향이 없다.
   - "마지막 완료 시도"는 시도한 순서(`createdAt`) 기준이다.
   - `attemptNo`는 같은 그룹에서 이 기록보다 먼저 만든 `failed` 아닌 시도 수 + 1이고, `remainingRetries = max(0, 3 − attemptNo)`다.
   - 10분 지난 `requested`를 `failed`로 바꾸는 처리는 요청이 올 때 그 기업의 모든 그룹에 한 번에 한다.
   - **하루 상한**은 공통 ADR-072 결정 5(3판)대로, 그날(Asia/Seoul) 그 기업의 생성 기록을 상태와 관계없이 모두 센다.
5. **완료 저장 실패**: 모두 작업 `FAILED` + `UPLOAD_FAILED`, 기록 `failed`(그룹 횟수에서 빠짐)다.
   - 해당하는 경우: 기록 없음, base64 해독 실패, 내용이 WebP가 아님(AI의 `mimeType`은 믿지 않음), `rocket.product-image.max-bytes` 초과, 업로드·DB 실패.
   - 업로드나 DB가 실패하면 같은 key로 보상 삭제한다(업로드 ADR과 같음).
6. **결과 값 검증**
   - `style`은 `package`·`combo`만 통과시키고, 그 밖이면 `null`이다.
   - `check.result`는 `pass`·`warn`·`unchecked`만 받는다. 아니거나 `check`가 객체가 아니면 `{result:"unchecked", reasons:[]}`로 바꾼다.
   - `reasons`는 `brand_trace`·`extra_text`·`title_mismatch`·`props`만 남긴다. 계약 밖 항목만 버리고 중복은 한 번만 둔다.
   - `promptVersion`·`width`·`height`는 브라우저에 보내지 않는다.
7. **AI 응답 크기 상한**
   - `image_draft` 작업 조회만 `base64Length(rocket.product-image.max-bytes) + 64KiB`(기본 5MB 기준 약 6.7MiB)로 늘린다. 계산은 `Integer.MAX_VALUE`를 넘지 않게 자른다.
   - 방식: `AiJobProgressHandler.maxResponseBytes()`가 종류별로 값을 정하고, `AiServerClient.getJob(…, maxResponseBytes)`가 그만큼만 읽는다.
   - 다른 종류와 접수 호출은 1MiB 그대로다.
   - 상한을 넘으면 크기만 담은 WARN과 503 `AI_UNAVAILABLE`이다.
8. **정리 작업**
   - 1시간마다 고정 지연으로 돌고, 한 번에 최대 500개를 본다.
   - 이미지마다 짧은 트랜잭션에서 **행을 먼저 지운다**: `delete … where id = ? and 대상 조건 returning storageKey`.
   - 지운 행이 있을 때만 저장소 파일을 지운다.
   - 수정본·상품이 그 사이 가리키게 되면 대상 조건이나 외래 키가 막는다. 그러면 롤백하고 WARN만 남긴다. 파일·행·수정본은 그대로다.
   - 저장소 삭제가 실패하면 롤백해 행을 남기고 ERROR 로그를 쓴다. 다음 실행이 다시 시도한다.
   - 설정: `rocket.image-generation.cleanup.enabled`(기본 true), `.interval`(1h), `.min-age`(24h), `.initial-delay`(1m). `SchedulingConfigurer`로 등록하고, `enabled=false`면 등록하지 않는다(테스트는 false).
9. **수정본 저장과 정리가 겹칠 때**: 수정본 저장에서 `productRevision_mainProductImageId_fkey` 위반만 400 `INVALID_INPUT`(`mainProductImageId`, "없는 이미지입니다.")으로 바꾼다. 다른 제약 위반은 그대로 올라간다.
10. **스키마**
    - 마이그레이션은 `V16__product_image_generation.sql`이다(develop의 월드컵 V13·V14·V15 뒤).
    - ADR의 인덱스 2개에 `("aiJobId")`(작업 조회가 기록을 찾음)와 `("productImageId")`(이미지 삭제 시 set null)를 더한다.

## 고려한 대안
- **중복 접수를 DB 부분 유니크 인덱스로 막기**: 위반이 AI 접수 뒤에 나면 이미 비용이 나간다. 그래서 기업 잠금으로 판정과 기록을 묶었다.
- **정리에서 파일을 먼저 지우고 행을 지우기(`select … for update` 후)**: 아직 커밋 전인 수정본이 이미지를 가리키면, 잠금을 기다린 뒤에도 조건을 다시 보지 않아 파일만 지워진다. reviewer가 postgres:17로 재현했고, 겹침 테스트에서 red로 확인했다.
- **모든 AI 응답의 상한을 올리기**: 다른 작업 종류까지 큰 응답을 받게 된다. 이미지 작업만 늘렸다.
- **`max-bytes`가 너무 크면 기동을 막기**: 서비스가 멈추는 쪽보다 상한을 잘라 계속 동작하는 쪽이 무해하다.
- **`check` 사유 하나라도 계약 밖이면 전체를 `unchecked`로**: 유효한 경고 사유까지 잃는다. 계약 밖 항목만 버린다.

## 영향
- 바뀌는 것
  - 새 패키지 `imagegeneration`
  - `AiServerClient`·`AiJobProgressHandler`·`AiJobService`(호출별 응답 상한)
  - `ProductDraftService`(FK 위반 400)
  - `ProductImage`(`generated`), `ImageFormat.detect(byte[])`
  - `ErrorCode` 4개, `RoleAccessRules`, V16
- 수정해야 할 문서: 백엔드 API 명세서 §6·§12, 데이터 스키마(`productImage.imageType`, `productImageGeneration`). 조승현 담당(ROC-300).
- 후속 작업: ROC-302와 실제 연동할 때 WebP 실측 크기·응답 상한 확인, ROC-304 시나리오 연결

## 확인 필요
- 서버 2대 이상: 잠금 두 가지(작업 단위, 기업 단위)와 처리 결과 기억은 서버 1대 전제다(AI 작업 보관소도 메모리라 같은 전제).
- 저장소 파일 삭제는 성공했는데 그 뒤 커밋이 실패하는 틈에는 파일 없는 행이 남을 수 있다. 막으려면 커밋 뒤 삭제 큐가 필요하다.
- 이미지 응답(최대 약 6.7MiB)을 읽을 때 일시 메모리가 응답의 몇 배가 될 수 있다. 측정하지 않았다.
- 실제 S3·실제 AI 서버로 확인하지 않았다.
- `name`·`keyFeatures`·`keywords` 길이 상한이 없다(설명 초안과 같음).
