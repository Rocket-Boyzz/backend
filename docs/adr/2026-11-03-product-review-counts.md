# 운영자 진열 요청 상태별 건수 API: GET /operator/product-reviews/counts

- 상태: 확정
- 날짜: 2026-11-03
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-176, Confluence 백엔드 API 명세서 §7(운영자 심사) · 데이터 스키마 productReview, frontend ReviewListPage(ROC-50), `2026-10-29-product-review-submit-approve.md`, `2026-10-29-role-access-rules.md`, `2026-10-29-confluence-spec-gaps.md`

## 배경
운영자 심사 목록 화면(frontend ReviewListPage)은 상태 탭마다 건수를 보여 준다. 목록 API(`GET /operator/product-reviews`)는 커서 페이지네이션이라 전체 건수를 주지 않고, 화면이 모든 페이지를 넘겨 세면 요청이 늘어난다.
API 명세서 §7에는 건수 API가 없고, Jira ROC-176은 경로와 응답 필드 이름을 backend가 정하라고 남겼다(예: `GET /api/v1/operator/product-reviews/counts` → `{ pending, approved, rejected }`).

## 결정

### `GET /api/v1/operator/product-reviews/counts` (운영자)
- 응답 200 `{ "pending": 3, "approved": 10, "rejected": 2 }`. 필드 세 개, 값은 0 이상 정수. 심사가 없는 상태도 빠뜨리지 않고 `0`으로 준다. 프론트 ReviewListPage가 이 키를 쓴다.
- 목록 API와 같은 기준으로 센다: `productReview.status`별 심사 행 수. 목록과 같은 조인(등록 건·기업·심사 대상 수정본)을 거쳐 세므로, 상태별 건수는 목록 API를 같은 `status`로 끝까지 넘긴 항목 수와 같다. 상태 값은 `ProductReview.STATUSES`(pending·approved·rejected)다.
- 쿼리 파라미터는 받지 않는다(보내도 쓰지 않는다). 목록의 `companyId` 필터에 맞춘 건수는 이번에 만들지 않는다(화면 탭 건수는 전체 기준).
- 권한은 `/operator/**` 경로 규칙 그대로: 토큰 없음 401 `UNAUTHORIZED`, 소비자·기업 403 `FORBIDDEN`(`2026-10-29-role-access-rules.md`). 서비스에서도 `Ownership.requireOperator`로 한 번 더 확인한다(목록·상세와 같음).
- 경로 충돌: 고정 경로 `/counts`는 Spring MVC에서 `/{productReviewId}` 패턴보다 먼저 고른다. 그래서 `counts`가 uuid 변환에 걸려 400·404가 나지 않고, 상세 경로는 그대로다.
- 한 번의 `group by status` 쿼리로 센다. `productReview_status_submittedAt_idx`(status, submittedAt) 인덱스가 있다.

## 고려한 대안
- 목록 응답에 `counts`나 `totalCount`를 붙임: 페이지마다 같은 집계를 반복하고, 목록 응답 모양(§7 `{ items, nextCursor }`)이 바뀐다.
- 경로 `/operator/product-review-counts`·`/operator/product-reviews/summary`: 자원 아래 하위 경로가 §3 경로 모양(복수형 자원 + 하위 경로)과 맞고, Jira 예시와 같아 `/counts`로 했다.
- 상태를 키로 하는 배열 `[{ status, count }]`: 프론트가 키로 바로 읽는 객체가 쓰기 쉽고, 상태가 세 개로 고정이라 객체로 했다.
- `companyId` 쿼리 파라미터: 지금 화면은 전체 건수만 쓴다. 필요해지면 목록과 같은 검증(400 `INVALID_INPUT` fields companyId)으로 더할 수 있다.

## 영향
- 바뀌는 것: `OperatorProductReviewController`(`/counts`), `ProductReviewService.counts`, `ProductReviewListQuery.countByStatus`(목록과 같은 조인), 응답 `ReviewCountsResponse`, 테스트 `ProductReviewApiTests`(건수·목록 일치·0건·권한·경로 충돌), README 주소 표.
- 수정해야 할 문서: 백엔드 API 명세서 §7에 건수 API 추가(`2026-10-29-confluence-spec-gaps.md` §7 행).
- frontend: ReviewListPage가 `{ pending, approved, rejected }`를 그대로 쓴다.

## 확인 필요
- 목록의 `companyId` 필터와 같은 범위의 건수가 필요한지(운영자 화면에서 기업별로 거를 때). 지금은 만들지 않았다.
