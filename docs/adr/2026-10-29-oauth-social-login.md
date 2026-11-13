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
- HTTP: Spring `RestClient` + `JdkClientHttpRequestFactory`(JDK HttpClient, 리다이렉트 따라가지 않음), 연결 3초·읽기 5초(`rocket.oauth.connect-timeout`·`read-timeout`), 재시도 없음(인가 코드는 한 번만 쓸 수 있다). 응답 본문은 64KB까지만 읽는다.
  - `SimpleClientHttpRequestFactory`(HttpURLConnection)는 쓰지 않는다. 스트리밍 모드에서 401 응답의 본문을 읽지 못해 제공자 `error` 코드로 분류할 수 없었다(Google `invalid_client`가 401).
  - 시간 상한: `read-timeout`은 요청 한 번 전체(응답 헤더와 본문까지)의 상한이다. Spring `JdkClientHttpRequest`가 요청을 보낸 뒤 이 시간이 지나면 응답을 취소하고 본문 스트림을 닫는다. 제공자 호출은 로그인 한 번에 두 번(토큰·사용자 정보)이라 전체는 약 10초(2 × 5초) 안에 끝난다. 별도의 전체 상한 설정은 두지 않았다. 헤더 뒤 본문이 늦게 오는 경우도 테스트로 확인했다.
- 프론트는 인가 요청 scope를 최소로 한다(Google `openid`만, 카카오·네이버는 콘솔 동의 항목에서 개인정보 항목을 받지 않게 설정).

### 입력·오류 처리 (확인 순서대로, 앞에서 걸린 것을 응답)
| 상황 | 응답 |
|---|---|
| `{provider}`가 kakao·naver·google이 아님(대소문자 구분) | 400 `UNSUPPORTED_PROVIDER` |
| 제공자의 client-id·client-secret 설정이 비어 있음 | 400 `UNSUPPORTED_PROVIDER`(이 서비스에서 쓰지 않는 제공자와 같다) |
| `code`·`redirectUri` 비어 있음, `redirectUri`가 허용 목록에 없음, 네이버 `state` 비어 있음 | 400 `INVALID_INPUT`, `details.fields`에 해당 항목 전부. 제공자를 부르지 않는다 |
| 제공자가 인가 코드를 거부: 카카오·Google `invalid_grant`(만료·사용됨·redirect_uri 불일치 포함, RFC 6749 §5.2), 네이버 `invalid_request`·`unauthorized_client`·`invalid_grant`(HTTP 200 본문으로도 옴) | 400 `INVALID_INPUT`, `fields: [{ field: "code" }]`. 제공자 오류 설명은 응답·로그에 넣지 않는다(카카오 KOE320 설명에 인가 코드 원문이 들어감) |
| Google 토큰 교환이 `redirect_uri_mismatch` | 400 `INVALID_INPUT`, `fields: [{ field: "redirectUri" }]` |
| 그 밖의 제공자 실패: 네트워크·제한 시간 초과·5xx·`invalid_client` 등 다른 오류 코드·JSON이 아닌 응답·`access_token`/고유 ID 없음·네이버 `resultcode`≠"00" | 500 `INTERNAL_ERROR`. WARN 로그에 제공자·단계·상태·제공자 오류 코드·예외 클래스 이름만 |
| 탈퇴한 계정 | 403 `ACCOUNT_WITHDRAWN` |

- redirect_uri 불일치 오류 확인(2026-10-29)
  - Google: `redirect_uri_mismatch`는 문서에 인가 요청 단계 오류로만 있다(web-server 문서 Step 3 Errors, OpenID Connect 문서 "Send an authentication request"). 토큰 교환(Step 5) 오류로는 `invalid_grant`만 적혀 있다. 토큰 교환에서 오면 원인이 프론트가 보낸 redirectUri(허용 목록에 있지만 인가 요청과 다른 값)이므로 방어적으로 400(redirectUri)으로 분류했다. 출처: https://developers.google.com/identity/protocols/oauth2/web-server, https://developers.google.com/identity/openid-connect/openid-connect
  - 카카오: 등록되지 않은 redirect_uri(KOE006)는 인가 코드 요청 단계 오류라 토큰 요청까지 오지 않는다. 토큰 요청의 redirect_uri 불일치(KOE303)는 `invalid_grant`라 위 규칙대로 400(code)이다. 그 밖의 토큰 요청 오류(`invalid_client` KOE010·KOE101·KOE114·KOE126·KOE127, `misconfigured` KOE009, `invalid_request` KOE237 요청 한도 초과 등)는 500이다. 출처: https://developers.kakao.com/docs/ko/kakaologin/trouble-shooting
- 로그: 네이버 `unauthorized_client`는 키 설정 오류일 수도 있어(토큰 폐기 표의 "client_id/client_secret 인증 실패") WARN, 그 밖의 인가 코드 거부는 INFO, 제공자 장애는 WARN. 제공자 `error` 값은 `[A-Za-z0-9_.-]` 밖의 문자를 지우고 64자에서 잘라 남긴다(로그 위조·원문 유출 방지).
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
- PKCE(프론트가 `code_challenge`로 인가 요청, 서버가 `code_verifier`를 토큰 요청에 보내 제공자가 검증): 세 제공자에 같은 방식으로 적용할 수 없어 쓰지 않았다(2026-10-29 공식 문서 확인).
  - Google: 지원한다. 설치형 앱 문서가 `code_verifier`·`code_challenge`(S256·plain)를 설명하고, discovery 문서의 `code_challenge_methods_supported`가 `plain`·`S256`이다. 웹 서버 앱 문서(이 흐름)에는 PKCE가 없다. 출처: https://developers.google.com/identity/protocols/oauth2/native-app, https://developers.google.com/identity/openid-connect/openid-connect
  - 카카오: REST API 문서의 인가 코드·토큰 요청 변수에 `code_challenge`·`code_verifier`가 없다. 출처: https://developers.kakao.com/docs/ko/kakaologin/rest-api
  - 네이버: 로그인 API 명세의 인가·토큰 요청 변수에 없다. 출처: https://developers.naver.com/docs/login/api/api.md
  - 이 서버는 client secret을 가진 기밀 클라이언트라 PKCE 없이도 시크릿 없는 쪽은 코드를 교환할 수 없다. 또 서버가 `code_verifier`를 확인하려면 인가 요청 때 만든 값을 로그인 요청까지 이어 줄 서버 상태(또는 서명한 값)가 필요한데, STATELESS 구성(ADR-008)에서 아직 정하지 않았다.
  - 남는 위험: 서버는 허용 redirectUri로 발급된 인가 코드라면 누가 보내도 교환한다. 공격자가 피해자 브라우저에 자기 계정의 코드를 주입하거나(로그인 CSRF), 허용 redirectUri에서 새어 나간 피해자 코드를 대신 보내면 서버만으로는 막지 못한다. 그래서 프론트의 state 확인이 필수다(아래 frontend 영향).

## 영향
- 바뀌는 것: backend `consumer`(`ConsumerController`·`ConsumerOAuthLoginService`·`ConsumerAccountService` 새 파일, `ConsumerRepository` 조회·`lastLoginAt` 갱신, `ConsumerSignupService` 메시지 상수), `consumer.oauth`(새 패키지), `common.security`(`SecurityConfig` 경로별 인증 관리자, `RoleAccessRules` 가입 완료 규칙, `JwtTokenService.accessOrSignupTokenDecoder`), `application.properties`(`rocket.oauth.*`), `.env.example`, README.
- 마이그레이션·`ErrorCode` 변경 없음.
- 배포: 제공자별 키와 `OAUTH_ALLOWED_REDIRECT_URIS`를 넣어야 그 제공자로 로그인할 수 있다. 키가 없어도 기동한다.
- frontend: **콜백의 state가 인가 요청 때 보낸 값과 다르면 `POST /consumers/oauth/{provider}`를 보내지 않는다(필수, 로그인 CSRF·인가 코드 주입 방지).** state는 요청마다 새로 만든 예측할 수 없는 값을 브라우저 세션 저장소에 두고 비교한 뒤 버린다. 서버는 state를 확인하지 않는다.
- frontend: 인가 요청에 쓴 redirectUri를 그대로 보내고, 네이버는 state도 보낸다. `isNew`로 프로필 입력 화면 여부를 나누고, signupToken은 10분 안에 `PUT /consumers/me/profile`의 Bearer로 쓴다. 400 `INVALID_INPUT`(code)이면 소셜 로그인을 처음부터 다시 한다.
- 수정해야 할 문서: 백엔드 API 명세서 §4·§14. §4 오류 표의 차이는 다음과 같다.

  | API | 명세 [초안] | 이 결정 이후 |
  |---|---|---|
  | `POST /consumers/oauth/{provider}` | 400 `UNSUPPORTED_PROVIDER`, 403 `ACCOUNT_WITHDRAWN`, 409 `NICKNAME_TAKEN` | 400 `UNSUPPORTED_PROVIDER`(키 미설정 포함), 400 `INVALID_INPUT`(code·redirectUri·state 누락, 허용되지 않은 redirectUri, 제공자가 거부한 인가 코드·redirectUri), 403 `ACCOUNT_WITHDRAWN`, 500 `INTERNAL_ERROR`(제공자 장애). `NICKNAME_TAKEN`은 닉네임을 이 요청에서 받지 않으므로 빠지고 `PUT /consumers/me/profile`로 옮긴다 |
  | `PUT /consumers/me/profile` | 400 `PROFILE_REQUIRED`, 400 `INVALID_PROFILE_VALUE` | 400 `PROFILE_REQUIRED`, 400 `INVALID_PROFILE_VALUE`, 400 `INVALID_INPUT`(닉네임 공백), 401 `UNAUTHORIZED`(signupToken 없음·만료·위조, refresh 토큰 등), 403 `FORBIDDEN`(기업·운영자), 409 `CONFLICT`(재가입·같은 signupToken 재사용·이미 가입한 소비자의 accessToken), 409 `NICKNAME_TAKEN` |
  | `GET /consumers/me` | `PUT /consumers/me/profile` 성공 응답과 같음 | 응답은 그대로(`accessToken`·`tokenType` 없음). 401 `UNAUTHORIZED`(토큰 없음·계정 없음), 403 `FORBIDDEN`(기업·운영자), 403 `ACCOUNT_WITHDRAWN` |

  - 요청·응답 모양: `POST`의 요청 본문 `{ code, redirectUri, state }`, 신규 소비자 응답 `{ signupToken, isNew: true, profileComplete: false }`. `PUT`은 `Authorization: Bearer {signupToken}`, 요청에 `nickname` 추가, 응답에 `accessToken`·`tokenType`과 refreshToken 쿠키 추가.

## 확인 필요
- 제공자 앱 등록·키 발급 담당과 시점(카카오 Client Secret 사용 설정, 동의 항목 최소화, 네이버 제공 정보 선택, Google OAuth 동의 화면).
- (dev 환경 해소: 공통 [ADR-034](https://rocket-boyzz.atlassian.net/wiki/spaces/VZCMZ/pages/8617985), 상태 제안 — redirectUri는 `접속 주소 + /oauth/callback/{kakao|naver|google}`, 허용 목록 `OAUTH_ALLOWED_REDIRECT_URIS`는 infra 워크플로가 Variable `DEV_BASE_URL`로 만든다) 운영 redirectUri 값(프론트 배포 주소, ADR-022). 운영·스테이징 환경은 ADR-022 미정이다.
- state 검증 위치: 지금은 프론트가 확인하고 서버는 네이버 토큰 요청에 넘기기만 한다. 서버 검증이 필요하면 서버 상태(또는 서명한 state)가 필요하다.
- 프로필(연령대·성별·닉네임) 수정 API가 필요한지. 필요하면 `PUT /consumers/me/profile`의 소비자 accessToken 409를 바꾼다.
- 탈퇴 API와 탈퇴 후 같은 제공자 계정으로 다시 가입할 수 있는지(지금은 403 `ACCOUNT_WITHDRAWN`이고, 가입 완료도 재가입 409).
- 네이버 `unauthorized_client`가 문서에서 "인증받지 않은 인가 코드"와 "client 인증 실패"(토큰 폐기 표) 두 뜻으로 쓰인다. 인가 코드 거부(400)로 처리했으므로 키 설정이 틀리면 500이 아니라 400으로 보인다. INFO 로그의 제공자 오류 코드로 구분한다.
- 제공자 장애용 502 오류 코드(후보 `OAUTH_PROVIDER_FAILED`). ROC-14(공통 오류 코드 목록 확정)에서 정한다.
- 연결 제한 시간 초과(접속 불가 주소)는 자동 테스트하지 않았다. 읽기 제한 시간 초과(헤더 지연·본문 지연)만 로컬 가짜 서버로 확인했다.
- 요청 횟수 제한이 없다. 로그인 한 번이 제공자 호출 두 번(최대 약 10초)을 만들고, 같은 IP·코드로 반복 요청을 막지 않는다. 로그인 무차별 대입 제한(`2026-10-29-jwt-auth.md` 확인 필요)과 같은 후속 Task에서 정한다. 카카오는 토큰 요청 한도를 넘으면 KOE237을 준다(지금은 500).
- PKCE 도입 여부: 카카오·네이버가 지원을 문서화하면, 또는 서버가 state·`code_verifier`를 보관할 방식이 정해지면 다시 본다.
- 오류 코드 이름은 제안이다. ROC-14에서 확정한다.
