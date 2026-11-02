# 진열 요청 반려와 수정 후 재요청: 사유 검사·재요청 조건

- 상태: 확정
- 날짜: 2026-11-02
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-130(에픽 07-03), Confluence 백엔드 API 명세서 §6(진열 요청)·§7(반려) · 데이터 스키마 productReview·productDraft · 공통 ADR-006·ADR-011·ADR-012·ADR-017 · FR-017·AIR-004·AC-06, `2026-10-29-product-review-submit-approve.md`, `2026-10-29-listed-product-edit-lock.md`, `2026-10-29-content-check.md`

## 배경
API 명세서 §7은 반려 API(`POST /operator/product-reviews/{productReviewId}/reject`)의 요청 `{ reason }`, 응답 `{ productReviewId, status, productDraftStatus }`, 오류 400 `REASON_REQUIRED`·409 `REVIEW_ALREADY_DECIDED`만 정했다. 사유 길이·공백뿐인 사유·없는 심사·다른 역할은 정하지 않았다.
재요청 전용 API는 없고 §6 진열 요청을 그대로 쓴다. 진열 요청 조건(필수 정보·대표 이미지, 최신 수정본의 최신 검사 pass, 심사 대기 없음)에는 "반려 뒤 수정본을 새로 저장해야 하는지"가 없다. Task 문구는 "기업이 수정한 최신 초안으로 재요청", 서비스 플로우 §5 그림은 "반려 사유와 수정 요청" 뒤 기업 검토에서 바로 진열 요청으로도 이어져 해석이 갈렸다.
ROC-114·ROC-132는 반려된 등록 건의 진열 요청을 409 `CONFLICT`로 막아 두고 ROC-130으로 넘겼다.

## 결정

### 반려 `POST /api/v1/operator/product-reviews/{productReviewId}/reject`
- 본문 `{ "reason": "…" }`. 사유는 앞뒤 공백을 지우고 검사·저장한다.
  - 없음·빈 값·공백뿐: 400 `REASON_REQUIRED`("반려 사유를 입력해 주세요.")
  - 공백을 지운 뒤 500자(코드 포인트) 초과: 400 `INVALID_INPUT`, `details.fields: [{ field: "reason", reason: "반려 사유는 500자 이내로 입력해 주세요." }]`
- 확인 순서: 운영자 아님 403 `FORBIDDEN` → 사유 400 → 없는 심사 404 `NOT_FOUND` → 대기 중이 아님 409 `REVIEW_ALREADY_DECIDED` → 등록 건이 `pending`이 아니거나 진열 상품이 있으면 409 `CONFLICT`. 404·403·409 `CONFLICT`는 승인 API와 같은 규칙이다.
- 잠금은 승인과 같은 순서(심사 행 → 등록 건 행, `SELECT … FOR UPDATE`). 같은 심사의 승인·반려가 겹쳐도 뒤의 요청은 앞의 결과를 읽고 409 `REVIEW_ALREADY_DECIDED`다.
- 기록: 심사 `status = rejected`, `reason`, `operatorId` = 토큰의 운영자, `reviewedAt` = 지금. 등록 건 `status = rejected`, `updatedAt` = 같은 시각.
- 응답 200 `{ productReviewId, status: "rejected", productDraftStatus: "rejected" }`.
- 기업은 등록 건 상세(`GET /product-drafts/{id}`)의 `reviews[].reason`으로 사유를 본다(기존 응답). 운영자 상세의 `history`에도 나온다.

### 재요청 `POST /api/v1/product-drafts/{productDraftId}/submit`
- 반려된 등록 건도 진열 요청할 수 있다. **단, 가장 최근 심사(반려된 심사)의 수정본이 지금 최신 수정본과 같으면(반려된 심사의 대상 수정본 이후에 저장한 수정본이 없으면) 409 `CONFLICT`.** 심사 대기 중에 저장한 수정본도 반려된 수정본과 다른 내용이므로, 그 수정본이 최신이면 반려 뒤 아무것도 저장하지 않아도 재요청할 수 있다. 새 오류 코드는 만들지 않는다(명세에 없는 상태 충돌은 공통 409 `CONFLICT`, `2026-10-29-product-review-submit-approve.md`).
- 반려된 심사의 대상 수정본 이후에 저장한 수정본이 최신이면(심사 대기 중 저장 포함) 진열 요청 조건을 처음 요청과 똑같이 본다: 필수 정보·대표 이미지(400 `REQUIRED_FIELD_MISSING`), 최신 수정본의 최신 검사 pass(400 `CONTENT_CHECK_FAILED`). 통과하면 새 `pending` 심사(심사 대상 = 지금의 최신 수정본)를 만들고 등록 건을 `pending`으로 바꾼다(201).
- 확인 순서는 그대로다: 404 → 403 → 헤더 400 → 같은 키 재생 → 상태 409(진열됨 `PRODUCT_LISTED` → 대기 `REVIEW_ALREADY_PENDING` → 반려 후 수정 없음 `CONFLICT`) → `NO_REVISION` → `REQUIRED_FIELD_MISSING` → `CONTENT_CHECK_FAILED`.
- **재요청은 새 `Idempotency-Key`로 보낸다.** 반려된 첫 요청의 키로 보내면 처음 응답(201, `status: pending`)이 재생되고 새 심사는 생기지 않는다(ROC-114 재생 규칙 그대로).
- 반려된 등록 건은 진열된 것이 아니므로 수정본 저장은 계속 허용된다(`2026-10-29-listed-product-edit-lock.md`).

## 고려한 대안
- 같은 수정본 재요청 허용: 서비스 플로우 그림과는 맞지만, 운영자가 반려한 내용 그대로 다시 심사 대기에 올라가 반려가 의미 없어진다. Task 문구("수정한 최신 초안")와도 어긋난다.
- 같은 수정본 재요청에 전용 코드(예: 409 `REVISION_NOT_CHANGED`): 프론트 안내를 나누기 쉽지만 명세에 없는 코드가 늘어난다. 공통 409 `CONFLICT` 원칙을 따랐다.
- 사유 길이 제한 없음 또는 1000자: 기업 화면에 그대로 보이는 문구라 500자면 충분하다고 봤다.

## 영향
- frontend: 운영자 상세에서 사유 입력 후 반려(빈 사유는 버튼 비활성 권장, 서버도 400). 기업 화면은 `reviews[0].reason`을 보여 주고, 반려된 심사의 대상 수정본 이후에 저장한 수정본이 최신이면(심사 대기 중 저장 포함) **새 키**로 진열 요청한다. 반려된 수정본이 아직 최신이면 409 `CONFLICT`. 409를 받은 키는 기록이 남지 않아, 수정본을 저장한 뒤 같은 키로 다시 보내도 된다.
- Confluence 백엔드 API 명세서 §6·§7에 반영할 내용은 `2026-10-29-confluence-spec-gaps.md`에 적었다.

## 확인 필요
- 반려 사유 500자 제한과 공백 처리는 명세에 없어 이 저장소에서 정했다. 명세 담당자 확인.
- 공통 07-01(상품 상태·전이 규칙 합의)에서 rejected → pending 전이와 "반려된 심사의 수정본 그대로는 재요청 불가"를 공통 규칙으로 올릴지.
- QA 저장소에 반려·재요청 시나리오(TC)가 생기면 이 저장소 .feature에 연결.
