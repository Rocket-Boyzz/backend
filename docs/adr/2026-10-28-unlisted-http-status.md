# 공통 상태 표에 없는 HTTP 오류는 Spring 상태를 유지한다

- 상태: 확정
- 날짜: 2026-10-28
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-102, Confluence 백엔드 API 명세서 §3 · 공통 ADR-011, PR Rocket-Boyzz/backend#39

## 배경
공통 오류 형식과 HTTP 상태 표(ADR-011)에는 405·406·415가 없다.
기존 코드는 405만 그대로 두고, 415·406·헤더 누락·`ResponseStatusException` 등은 500 INTERNAL_ERROR로 처리했다.
`Accept`가 JSON을 허용하지 않으면 빈 본문이나 Whitelabel HTML이 나가는 등 기준이 섞여 있어 ROC-102에서 정해야 했다.

## 결정
- 스스로 HTTP 상태를 가진 Spring MVC 예외(`org.springframework.web.ErrorResponse` 구현체)는 그 상태를 유지하고, 본문만 공통 오류 형식 `{ error: { code, message, requestId, details } }`으로 응답한다.
- 상태별 `code`는 `ErrorCode`에서 상태가 같은 값을 쓴다.
  - 405 `METHOD_NOT_ALLOWED`
  - 406 `NOT_ACCEPTABLE`
  - 415 `UNSUPPORTED_MEDIA_TYPE`
  - 400·401·403·404·409는 기존 `INVALID_INPUT`·`UNAUTHORIZED`·`FORBIDDEN`·`NOT_FOUND`·`CONFLICT`
- `ErrorCode`에 대응하는 값이 없는 4xx(예: 413)는 400 `INVALID_INPUT`으로 응답한다. 5xx는 500 `INTERNAL_ERROR`로 응답하고 ERROR 로그를 남긴다.
- 오류 응답의 `Content-Type`은 `Accept`와 관계없이 `application/json`으로 고정한다.
- 구현: `GlobalExceptionHandler.handleUnexpected`, `ErrorCode.fromStatus`.
- 오류 로그 형식(4xx WARN·5xx ERROR, 접근 로그의 code)은 [`2026-11-02-request-error-logging.md`](2026-11-02-request-error-logging.md)를 따른다.

## 고려한 대안
- 표에 있는 상태만 쓰고 405·406·415도 400 `INVALID_INPUT`으로 통일: HTTP 의미(메서드·형식 협상 오류)가 흐려지고, 기존 405 동작도 바꿔야 해서 고르지 않았다.

## 영향
- 바뀌는 것: backend `GlobalExceptionHandler`, `ErrorCode`(PR #39). 브라우저는 405·406·415도 `error.code`로 받는다.
- 수정해야 할 문서: 공통 ADR-011 HTTP 표와 백엔드 API 명세서 §3 상태 표에 405·406·415 행 추가 여부, `.claude/skills/api-convention`의 HTTP 표
- 후속 작업: ROC-14(공통 오류 코드 목록 확정)

## 확인 필요
- `NOT_ACCEPTABLE`·`UNSUPPORTED_MEDIA_TYPE` 등 공통 오류 코드 이름은 제안이다. ROC-14에서 확정한다.
- 413(업로드 크기 초과)을 400 `INVALID_INPUT`으로 보낼지. 이미지 업로드는 명세상 400 `IMAGE_TOO_LARGE`를 쓴다.
- 프론트엔드와 함께 써야 하는 결정으로 판단되면 Confluence 공통 ADR로 올린다.
