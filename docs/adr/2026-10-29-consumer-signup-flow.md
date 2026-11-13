# 소비자 가입은 프로필 입력 때 계정과 로그인 수단을 함께 만든다

- 상태: 확정
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-107(후속 ROC-109·ROC-119), Confluence 백엔드 API 명세서 §4·§14 · 데이터 스키마 consumer·consumerIdentity · 공통 ADR-005 · NFR-007

## 배경
API 명세서 §4 [초안]은 소셜 로그인 직후 소비자 계정을 만들고, 연령대·성별은 나중에 프로필 API로 채우는 흐름이다.
데이터 스키마의 `consumer."ageGroup"`·`gender`·`nickname`은 NOT NULL이라 OAuth 직후에는 계정 행을 만들 수 없다.
ROC-107에서 연령대·성별 필수 검증과 저장을 구현하려면 계정이 언제 생기는지부터 정해야 했다.

## 결정
- 소셜 로그인으로 처음 온 소비자는 OAuth 확인 뒤 provider·providerUid를 담은 짧은 가입용 토큰(`signupToken`)만 받는다.
- 프로필(닉네임·연령대·성별)을 입력할 때 `consumer`와 `consumerIdentity`를 한 트랜잭션에서 만든다. 둘 중 하나가 실패하면 둘 다 남지 않는다.
- 닉네임은 가입 때 소비자가 직접 입력한다. OAuth 제공자에게서 받지 않는다(NFR-007).
- `consumer."ageGroup"`·`gender`·`nickname`의 NOT NULL은 데이터 스키마 그대로 유지한다.
- 가입이 끝나기 전의 입력은 서버에 임시 저장하지 않는다(ADR-005).
- 구현: `consumer.ConsumerSignupService.signUp(provider, providerUid, nickname, ageGroup, gender)`. HTTP 엔드포인트와 가입용 토큰은 ROC-109·ROC-119에서 붙였다(`2026-10-29-jwt-auth.md` 가입용 토큰 10분, `2026-10-29-oauth-social-login.md` `PUT /consumers/me/profile`).

## 고려한 대안
- OAuth 직후 연령대·성별이 비어 있는(null) 계정 생성(API 명세 §4 [초안] 방식): 스키마의 NOT NULL과 충돌하고, 프로필을 입력하지 않은 계정이 남아 집계에서 따로 걸러야 해서 고르지 않았다.
- 프론트가 OAuth 결과(인가 코드)와 프로필을 한 요청으로 전송: 인가 코드가 만료되기 전에 소비자가 프로필 입력을 끝내야 해서 고르지 않았다.

## 영향
- 바뀌는 것: API 명세 §4 `POST /consumers/oauth/{provider}` 응답(신규 소비자면 `consumer` 대신 `signupToken`), `PUT /consumers/me/profile`(가입용 토큰으로 계정 생성).
- 수정해야 할 문서: 백엔드 API 명세서 §4·§14
- 후속 작업: frontend 가입 화면 흐름(OAuth → 프로필 입력 → 가입 완료), ROC-109(토큰), ROC-119(OAuth)

## 확인 필요
- ~~가입용 토큰의 만료 시간·전달 방식과 엔드포인트 모양은 ROC-109·ROC-119에서 정한다.~~ 해소: `2026-10-29-jwt-auth.md`·`2026-10-29-oauth-social-login.md`
- 닉네임 길이·허용 문자 규칙이 문서에 없다. 지금은 공백만 막는다(`2026-10-29-signup-validation-rules.md`).
- 프론트엔드·API 명세 담당과 공유해 Confluence 공통 ADR로 올릴지.
