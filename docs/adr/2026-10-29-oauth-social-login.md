# 소비자 소셜 로그인은 인가 코드를 백엔드가 교환하고, 같은 제공자의 같은 고유 ID만 같은 계정이다

- 상태: 확정
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-119(선행 ROC-107·ROC-109·ROC-110), Confluence 백엔드 API 명세서 §4·§13 · 공통 ADR-008·ADR-009·ADR-018 · NFR-007, `2026-10-29-consumer-signup-flow.md`, `2026-10-29-jwt-auth.md`, `2026-10-29-role-access-rules.md`, `2026-10-29-signup-validation-rules.md`

## 배경
ADR-008·009는 소비자가 카카오·네이버·Google 소셜 로그인으로 들어온다고 정했지만 리다이렉트 흐름은 정하지 않았다.
API 명세서 §4 [초안]의 `POST /consumers/oauth/{provider}`는 "요청 본문은 소셜 로그인 흐름이 정해지면 채웁니다", "같은 provider + providerUid면 기존 계정으로 로그인합니다. 이메일은 받지 않습니다"까지만 적었다.
`2026-10-29-consumer-signup-flow.md`는 처음 온 소비자에게 가입용 토큰(signupToken)만 주고 프로필 입력 때 계정을 만든다고 정했고, 엔드포인트 모양은 ROC-119로 넘겼다.
`2026-10-29-role-access-rules.md`는 `PUT /consumers/me/profile`을 소비자 역할로 막아 두어, 가입용 토큰으로 이 경로를 부를 방법을 함께 정해야 했다.

## 결정
### 흐름 (인가 코드 전달, 사용자 결정)
1. 프론트가 제공자 로그인 화면으로 보내고(state 생성·확인은 프론트), 돌아온 `code`를 받는다.
2. 프론트 → `POST /api/v1/consumers/oauth/{provider}` 본문 `{ "code", "redirectUri", "state" }`.
   - `state`는 네이버만 쓴다(네이버 토큰 발급 요청의 필수 변수). 서버는 값이 맞는지 확인하지 않는다. 생성한 쪽(프론트)이 콜백에서 확인한다. 카카오·Google 요청에서는 무시한다.
3. 백엔드가 client secret으로 제공자 토큰 엔드포인트에서 토큰을 받고, 사용자 정보 API에서 **고유 ID만** 읽는다. 제공자 access token은 그 자리에서 버린다(저장·로그 안 함). 이메일·이름 등은 응답에 있어도 읽지 않고 저장하지 않는다(ADR-018, NFR-007).
4. 응답(모두 200)
   - 기존 회원(같은 provider + providerUid), `status=active`: `{ accessToken, tokenType: "Bearer", consumer: { id, nickname, ageGroup, gender }, isNew: false, profileComplete: true }` + refreshToken 쿠키. `lastLoginAt` 갱신.
   - 기존 회원, `status=withdrawn`: 403 `ACCOUNT_WITHDRAWN`.
   - 신규: `{ signupToken, isNew: true, profileComplete: false }`. accessToken·consumer·쿠키 없음. 계정을 만들지 않는다.
5. 가입 완료: `PUT /api/v1/consumers/me/profile`, `Authorization: Bearer {signupToken}`, 본문 `{ nickname, ageGroup, gender }`.
   - `ConsumerSignupService.signUp`으로 consumer + consumerIdentity를 한 트랜잭션에서 만든다.
   - 200 `{ id, nickname, ageGroup, gender, profileComplete: true, accessToken, tokenType: "Bearer" }` + refreshToken 쿠키(가입 직후 로그인 상태). 기업 가입처럼 가입은 로그인이 아니라 `lastLoginAt`은 채우지 않는다.
   - 오류는 ROC-107 규칙 그대로(`PROFILE_REQUIRED`·`INVALID_PROFILE_VALUE`·닉네임 공백 `INVALID_INPUT`·재가입 409 `CONFLICT`·`NICKNAME_TAKEN`). 같은 signupToken을 두 번 쓰면 두 번째는 재가입 409 `CONFLICT`.
6. `GET /api/v1/consumers/me`(소비자 accessToken): 200 `{ id, nickname, ageGroup, gender, profileComplete: true }`. 탈퇴 계정 403 `ACCOUNT_WITHDRAWN`, 계정 없음 401 `UNAUTHORIZED`(토큰 갱신과 같은 규칙).

### 계정 연결 (같은 제공자만, 사용자 결정)
- 같은 provider + providerUid면 기존 계정으로 로그인한다. 다른 제공자는 별도 계정이다. 이메일을 받지 않아 같은 사람인지 알 수 없다.
- 다른 제공자 계정을 추가로 연결하는 API는 만들지 않는다.

### 제공자 엔드포인트 (2026-10-29 공식 문서 확인)
| 제공자 | 토큰 | 사용자 정보 | 고유 ID | 출처 |
|---|---|---|---|---|
| kakao | `POST https://kauth.kakao.com/oauth/token`, `grant_type=authorization_code`, `client_id`(REST API 키), `redirect_uri`, `code`, `client_secret` | `GET https://kapi.kakao.com/v2/user/me`, `Authorization: Bearer` | `id`(Long) | https://developers.kakao.com/docs/ko/kakaologin/rest-api, 오류 https://developers.kakao.com/docs/ko/kakaologin/trouble-shooting |
| naver | `POST https://nid.naver.com/oauth2.0/token`, `grant_type=authorization_code`, `client_id`, `client_secret`, `code`, `state`(발급 때 필수). 요청 변수 표에 `redirect_uri` 없음 | `GET https://openapi.naver.com/v1/nid/me`, `Authorization: Bearer` | `response.id`(String, 앱마다 다름). `resultcode`가 "00"일 때만 | https://developers.naver.com/docs/login/api/api.md, https://developers.naver.com/docs/login/profile/profile.md |
| google | `POST https://oauth2.googleapis.com/token`, `code`, `client_id`, `client_secret`, `redirect_uri`, `grant_type=authorization_code` | `GET https://openidconnect.googleapis.com/v1/userinfo`(discovery의 `userinfo_endpoint`), `Authorization: Bearer` | `sub` | https://developers.google.com/identity/protocols/oauth2/web-server, https://accounts.google.com/.well-known/openid-configuration |

- 구현: `consumer.oauth.OAuthProviderClient` 인터페이스, `KakaoOAuthClient`·`NaverOAuthClient`·`GoogleOAuthClient`(공통 흐름은 `AbstractOAuthProviderClient`). 엔드포인트 주소는 설정값(`rocket.oauth.{provider}.token-uri`·`user-info-uri`)이고 기본값은 위 표다. 테스트만 가짜 서버 주소로 바꾼다.
- HTTP: Spring `RestClient` + `SimpleClientHttpRequestFactory`, 연결 3초·읽기 5초(`rocket.oauth.connect-timeout`·`read-timeout`), 재시도 없음(인가 코드는 한 번만 쓸 수 있다). 응답 본문은 64KB까지만 읽는다.
- 프론트는 인가 요청 scope를 최소로 한다(Google `openid`만, 카카오·네이버는 콘솔 동의 항목에서 개인정보 항목을 받지 않게 설정).

### 입력·오류 처리 (확인 순서대로, 앞에서 걸린 것을 응답)
| 상황 | 응답 |
|---|---|
| `{provider}`가 kakao·naver·google이 아님(대소문자 구분) | 400 `UNSUPPORTED_PROVIDER` |
| 제공자의 client-id·client-secret 설정이 비어 있음 | 400 `UNSUPPORTED_PROVIDER`(이 서비스에서 쓰지 않는 제공자와 같다) |
| `code`·`redirectUri` 비어 있음, `redirectUri`가 허용 목록에 없음, 네이버 `state` 비어 있음 | 400 `INVALID_INPUT`, `details.fields`에 해당 항목 전부. 제공자를 부르지 않는다 |
| 제공자가 인가 코드를 거부: 카카오·Google `invalid_grant`(만료·사용됨·redirect_uri 불일치 포함, RFC 6749 §5.2), 네이버 `invalid_request`·`unauthorized_client`·`invalid_grant`(HTTP 200 본문으로도 옴) | 400 `INVALID_INPUT`, `fields: [{ field: "code" }]`. 제공자 오류 설명은 응답·로그에 넣지 않는다(카카오 KOE320 설명에 인가 코드 원문이 들어감) |
| 그 밖의 제공자 실패: 네트워크·제한 시간 초과·5xx·`invalid_client` 등 다른 오류 코드·JSON이 아닌 응답·`access_token`/고유 ID 없음·네이버 `resultcode`≠"00" | 500 `INTERNAL_ERROR`. WARN 로그에 제공자·단계·상태·제공자 오류 코드·예외 클래스 이름만 |
| 탈퇴한 계정 | 403 `ACCOUNT_WITHDRAWN` |

- 제공자 장애는 공통 상태 표상 502(외부 데이터 조회 실패)가 맞지만, 공통 502 코드가 없다. 새 코드를 만들지 않고 500 `INTERNAL_ERROR`로 둔다. 후보 이름: `OAUTH_PROVIDER_FAILED`(502).
- 로그 금지: client secret, 제공자 access token·응답 원문, 인가 코드, 개인정보. 요청·설정 객체의 `toString`도 이 값을 빼고 찍는다.

### redirectUri 허용 목록
- `rocket.oauth.allowed-redirect-uris`(환경변수 `OAUTH_ALLOWED_REDIRECT_URIS`, 쉼표 구분). 정확히 같은 문자열만 허용한다(끝 `/`·쿼리·대소문자 차이도 거부). 목록이 비어 있으면 모두 거부한다.
- 이유: 목록에 없는 주소로 발급된(다른 사이트가 가로챈) 인가 코드를 이 서버의 client secret으로 교환하지 못하게 한다. 제공자 콘솔에 등록한 Redirect URI와 같은 값을 넣는다.

### 가입용 토큰을 받는 경로 (`PUT /consumers/me/profile`만)
- Spring Security Resource Server에 경로별 인증 관리자(`AuthenticationManagerResolver`)를 둔다. `PUT /api/v1/consumers/me/profile`만 accessToken 또는 signupToken을 받고(`JwtTokenService.accessOrSignupTokenDecoder`), 나머지 경로는 지금처럼 accessToken만 받는다. 그래서 signupToken을 다른 경로(`GET /consumers/me` 포함)에 보내면 401 `UNAUTHORIZED`이고, 끝에 `/`를 붙인 경로도 401이다.
- signupToken 주체는 `JwtTokenService.SignupClaims(provider, providerUid)`, 권한 `ROLE_SIGNUP`. `RoleAccessRules`에 `PUT /consumers/me/profile` → 소비자 또는 `SIGNUP` 규칙을 `/consumers/me/**`보다 먼저 둔다. 기업·운영자 accessToken은 403 `FORBIDDEN`.
- 이미 가입한 소비자의 accessToken으로 부르면 409 `CONFLICT` "이미 가입된 계정입니다."(재가입과 같은 코드·메시지). 명세 §4는 이 경로를 "연령대·성별 저장"이라고만 했고 프로필 수정 요구는 문서에 없어, 이번 Task 목적(가입 완료)만 구현했다.

### 설정·환경변수
| 설정 | 환경변수 | 기본값 |
|---|---|---|
| `rocket.oauth.{kakao,naver,google}.client-id`·`client-secret` | `KAKAO_CLIENT_ID`·`KAKAO_CLIENT_SECRET`, `NAVER_…`, `GOOGLE_…` | 빈 값(그 제공자 비활성) |
| `rocket.oauth.allowed-redirect-uris` | `OAUTH_ALLOWED_REDIRECT_URIS` | 빈 값(모두 거부) |
| `rocket.oauth.connect-timeout`·`read-timeout` | - | 3s·5s |
| `rocket.oauth.{provider}.token-uri`·`user-info-uri` | - | 위 표의 공식 주소 |

## 고려한 대안
- 프론트가 제공자 access token을 받아 백엔드에 전달: client secret 없이 토큰을 받는 흐름(implicit 등)이 필요하고, 다른 앱에서 발급된 토큰을 넘겨도 구분하기 어렵다. 사용자가 인가 코드 전달을 골랐다.
- 백엔드가 제공자 리다이렉트를 직접 받는 흐름(Spring Security OAuth2 Client 로그인): 서버 세션·리다이렉트 상태가 필요해 STATELESS·JWT 구성(ADR-008)과 맞지 않고, 신규 소비자의 signupToken을 프론트에 넘기는 방식이 또 필요하다.
- Google `id_token`의 `sub`를 바로 쓰기: 서명·`aud`·`iss` 검증에 JWKS 조회가 더 필요하다. 세 제공자가 같은 방식(사용자 정보 API)이 되도록 userinfo를 썼다.
- 다른 제공자도 같은 사람으로 연결(이메일 기준): 이메일을 받지 않기로 했다(08, NFR-007). 사용자가 같은 제공자만 연결을 골랐다.
- signupToken 전용 새 경로(예: `POST /consumers`): 명세 §4의 `PUT /consumers/me/profile`을 가입 완료로 쓰기로 한 가입 흐름 ADR과 맞춰 경로를 늘리지 않았다.
- 소비자 accessToken으로 부르면 프로필 수정: 문서에 수정 요구가 없고, 연령대·성별은 집계 기준이라 바꾸는 규칙(이력·지표 영향)이 따로 필요하다. 409로 막았다.
- 제공자 장애를 502 + 새 코드: 명세에 없는 코드를 만들지 않기로 해 500 `INTERNAL_ERROR`로 두었다.

## 영향
- 바뀌는 것: backend `consumer`(`ConsumerController`·`ConsumerOAuthLoginService`·`ConsumerAccountService` 새 파일, `ConsumerRepository` 조회·`lastLoginAt` 갱신, `ConsumerSignupService` 메시지 상수), `consumer.oauth`(새 패키지), `common.security`(`SecurityConfig` 경로별 인증 관리자, `RoleAccessRules` 가입 완료 규칙, `JwtTokenService.accessOrSignupTokenDecoder`), `application.properties`(`rocket.oauth.*`), `.env.example`, README.
- 마이그레이션·`ErrorCode` 변경 없음.
- 배포: 제공자별 키와 `OAUTH_ALLOWED_REDIRECT_URIS`를 넣어야 그 제공자로 로그인할 수 있다. 키가 없어도 기동한다.
- frontend: 인가 요청에 쓴 redirectUri를 그대로 보내고, 네이버는 state도 보낸다. `isNew`로 프로필 입력 화면 여부를 나누고, signupToken은 10분 안에 `PUT /consumers/me/profile`의 Bearer로 쓴다. 400 `INVALID_INPUT`(code)이면 소셜 로그인을 처음부터 다시 한다.
- 수정해야 할 문서: 백엔드 API 명세서 §4(`POST /consumers/oauth/{provider}` 요청 본문·신규 응답, `PUT /consumers/me/profile` 인증·응답에 accessToken, 409 `CONFLICT`), §14.

## 확인 필요
- 제공자 앱 등록·키 발급 담당과 시점(카카오 Client Secret 사용 설정, 동의 항목 최소화, 네이버 제공 정보 선택, Google OAuth 동의 화면).
- 운영 redirectUri 값(프론트 배포 주소, ADR-022).
- state 검증 위치: 지금은 프론트가 확인하고 서버는 네이버 토큰 요청에 넘기기만 한다. 서버 검증이 필요하면 서버 상태(또는 서명한 state)가 필요하다.
- 프로필(연령대·성별·닉네임) 수정 API가 필요한지. 필요하면 `PUT /consumers/me/profile`의 소비자 accessToken 409를 바꾼다.
- 탈퇴 API와 탈퇴 후 같은 제공자 계정으로 다시 가입할 수 있는지(지금은 403 `ACCOUNT_WITHDRAWN`이고, 가입 완료도 재가입 409).
- 네이버 `unauthorized_client`가 문서에서 "인증받지 않은 인가 코드"와 "client 인증 실패"(토큰 폐기 표) 두 뜻으로 쓰인다. 인가 코드 거부(400)로 처리했으므로 키 설정이 틀리면 500이 아니라 400으로 보인다. INFO 로그의 제공자 오류 코드로 구분한다.
- 제공자 장애용 502 오류 코드(후보 `OAUTH_PROVIDER_FAILED`). ROC-14(공통 오류 코드 목록 확정)에서 정한다.
- 연결 제한 시간 초과(접속 불가 주소)는 자동 테스트하지 않았다. 읽기 제한 시간 초과만 로컬 가짜 서버로 확인했다.
- 오류 코드 이름은 제안이다. ROC-14에서 확정한다.
