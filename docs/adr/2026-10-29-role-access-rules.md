# 역할별 접근은 경로 규칙으로, 기업·소비자 소유는 토큰 계정으로 확인한다

- 상태: 일부 대체됨(`PUT /consumers/me/profile`은 소비자 또는 가입용 토큰(`SIGNUP`) 허용, 그 밖의 `/consumers/me/**`보다 먼저 적용 → [2026-10-29-oauth-social-login.md](2026-10-29-oauth-social-login.md))
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-110(선행 ROC-109), Confluence 백엔드 API 명세서 §3·§4~§12·§13 · 공통 ADR-009 · BR-005·BR-006 · NFR-006 · FR-003 · AC-10, `2026-10-29-jwt-auth.md`

## 배경
ROC-109는 accessToken 인증만 확인하고, 권한(authority)에 `ROLE_CONSUMER`·`ROLE_COMPANY`·`ROLE_OPERATOR`를 넣어 두었다.
API 명세서 §3 [초안]은 영역별로 비회원·소비자·기업·운영자의 사용 범위를 정하고, §13은 "URL의 ID를 믿지 않고 토큰의 계정 ID와 역할로 소유 여부를 확인한다", "기업 A가 기업 B의 등록 건·상품·대시보드·인사이트를 요청하면 거부하고 B의 데이터를 돌려주지 않는다"고 정했다.
명세는 경로별 호출자와 오류 코드 이름(`FORBIDDEN_COMPANY`·`CONSUMER_ONLY`·`FORBIDDEN_ORDER`)만 주고, 역할 검사를 어디서 할지, 역할이 맞지 않을 때 어느 코드를 쓸지, 표에 없는 경로를 어떻게 할지는 정하지 않았다.
기능 API(상품·주문·이벤트·심사)는 아직 없고 다른 Task에서 여러 사람이 만든다.

## 결정
- 역할 확인은 두 단계로 나눈다.
  1. 경로별 역할 규칙: Spring Security `authorizeHttpRequests`에서 컨트롤러보다 먼저 거른다(`common.security.RoleAccessRules`).
  2. 소유 확인: 역할이 맞아도 남의 자원일 수 있어 서비스에서 자원을 읽은 뒤 확인한다(`common.security.Ownership`).
- 경로별 역할 규칙(Base `/api/v1`, 명세 §4~§12의 호출자에서 유도). 역할 영역은 메서드와 관계없이 경로 접두로 나눈다. `/**`는 접두 경로 자체와 끝에 `/`가 붙은 경로까지 잡는다.

  | 경로 | 명세 # | 허용 | 역할 불일치 코드 |
  |---|---|---|---|
  | `POST /consumers/oauth/{provider}`, `POST /companies/bizno-check`, `POST /companies`, `POST /companies/login`, `POST /operators/login`, `POST /auth/refresh`, `POST /auth/logout` | 1·4~8 | 공개(토큰을 읽지 않음) | - |
  | `/consumers/me/**` | 2·3 | 소비자 | `FORBIDDEN` |
  | `GET /categories` | 9 | 로그인한 모든 역할 | - |
  | `/categories/*/price-stats/**` | 10 | 기업 | `FORBIDDEN` |
  | `/idea-analyses/**`, `/product-images/**`, `/product-drafts/**`, `/intro-drafts/**` | 11~18 | 기업 | `FORBIDDEN` |
  | `/operator/**` | 19~22 | 운영자 | `FORBIDDEN` |
  | `/company/**` | 23·24·31·32 | 기업 | `FORBIDDEN` |
  | `/products/**` | 25·26 | 소비자·운영자 | `FORBIDDEN` |
  | `/virtual-orders/**`, `/events/**` | 27~30 | 소비자 | `CONSUMER_ONLY` |
  | `/world-cups/**`(월드컵 조회·결과 저장, ROC-288·289) | - (명세 번호 없음) | 소비자 | `CONSUMER_ONLY` |
  | `/ai-jobs/**` | 33 | 기업 | `FORBIDDEN` |
  | 그 밖의 경로 | - | 로그인한 모든 역할(인증만 확인) | - |

  - 샘플 API(`/hello/**`)와 `GET /actuator/health/**`는 ROC-109 그대로 공개다. `GET /actuator/prometheus`도 공개다(Prometheus가 토큰 없이 수집, ROC-105·공통 ADR-046 결정 7). ROC-326부터 엔드포인트 자체는 `ACTUATOR_EXPOSURE`로 켠 환경에만 있다.
  - 소셜 로그인(#1)·사업자등록번호 확인(#4)은 아직 구현 전이지만 명세 호출자(비회원)대로 공개 경로에 미리 넣었다. 역할 표에 따른 경로 규칙을 한곳(이 Task)에서 정의하기 위해서이고, 핸들러가 없는 동안에는 404라 열어 둬도 노출되는 것이 없다.
- 403 코드 선택: 역할이 맞지 않으면 공통 `FORBIDDEN`. 단 가상 주문·행동 이벤트 경로는 명세 오류 표대로, 월드컵 경로(`/world-cups/**`)는 같은 소비자 전용 규칙으로 `CONSUMER_ONLY`. `AccessDeniedHandler`가 요청 경로로 고르고(`RoleAccessRules.deniedCode`), 이 경로 목록은 역할 규칙과 같은 상수(`CONSUMER_ONLY_PATHS`)를 써서 둘이 어긋나지 않게 한다. 비회원은 ROC-109대로 401 `UNAUTHORIZED`. 모두 공통 오류 형식과 같은 `requestId`로 응답한다.
- 소유 확인(`Ownership`, 정적 메서드):
  - `requireCompany(account)` → 기업 ID(= 기업 계정 ID). 기업이 아니면 403 `FORBIDDEN`.
  - `requireOwnedBy(account, resourceCompanyId)` → 다른 기업이면 403 `FORBIDDEN_COMPANY`. 소유 기업이 `null`인 자원도 거부한다.
  - `requireConsumer(account)` → 소비자 ID. 소비자가 아니면 403 `FORBIDDEN`.
  - `requireOrderOwner(account, orderConsumerId)` → 다른 소비자의 주문이면 403 `FORBIDDEN_ORDER`.
  - `requireOperator(account)` → 운영자 ID(심사 결과에 심사한 운영자로 남긴다). 운영자가 아니면 403 `FORBIDDEN`. ROC-114에서 추가.
  - `isOwnedBy(account, resourceCompanyId)` → `requireOwnedBy`가 통과시키는 경우인지 예외 없이 `true`/`false`로 판정한다(기업 계정이고 소유 기업이 같을 때만 `true`, 소유 기업 `null`은 `false`). 응답 없이 부수 효과를 낼지만 정할 때 쓰고(진열 요청 첫 단계의 문구 검사), 오류 응답은 이어서 `requireOwnedBy`로 낸다. ROC-129에서 추가.
  - 로그인하지 않은 계정(`null`)은 401 `UNAUTHORIZED`.
  - 역할 확인은 경로 규칙이 빠졌을 때를 대비한 이중 확인이라 공통 `FORBIDDEN`을 쓴다. 기능별 코드는 소유자가 다를 때만 쓴다.
  - 소유자는 토큰의 계정으로만 정한다. URL 경로·쿼리·본문의 `companyId`·`consumerId`는 쓰지 않고, URL의 자원 ID로 DB에서 읽은 자원의 소유자 값과 비교한다.
  - 소유 확인은 자원 데이터를 응답에 싣기 전, AI 서버 호출·쓰기보다 먼저 한다. 오류 메시지·`details`에 자원 값을 넣지 않는다(AC-10).
  - 목록은 하나씩 거르지 않고 토큰의 계정 ID를 조회 조건으로 쓴다.
- 오류 코드 추가(`ErrorCode`, 공통 코드 뒤에 둬서 `fromStatus(403)`은 계속 `FORBIDDEN`): `FORBIDDEN_COMPANY` "다른 기업의 데이터에는 접근할 수 없습니다.", `CONSUMER_ONLY` "소비자 계정만 이용할 수 있습니다.", `FORBIDDEN_ORDER` "다른 소비자의 주문에는 접근할 수 없습니다.". 이름은 명세 그대로, 메시지는 명세에 없어 정했다.
- 표에 없는 경로는 지금처럼 인증만 확인한다(기본 거부로 바꾸지 않는다). 새 API를 표에 없는 경로로 만들면 `RoleAccessRules`·README 표·이 ADR을 함께 고친다.
- 아직 구현되지 않은 경로에도 규칙을 먼저 둔다. 기능 API를 여러 사람이 따로 만들어서, 각자 역할 검사를 넣는 방식이면 빠뜨리기 쉽다. 경로가 명세대로면 따로 설정하지 않아도 역할이 걸러진다.

## 고려한 대안
- 컨트롤러마다 `@PreAuthorize`(메서드 보안): 역할 규칙이 여러 파일에 흩어지고, 아직 없는 API에는 걸 수 없으며, 붙이지 않은 메서드는 그대로 열린다. 경로 규칙 한 곳에 두었다.
- 표에 없는 경로를 기본 거부(`denyAll`): 규칙 누락을 막는 효과는 크지만, 새 API마다 규칙을 먼저 넣지 않으면 403이 나 원인 찾기가 어렵고, 기존 테스트 전용 보호 경로(`/test/me`)의 의미가 바뀐다. 명세 33개 경로(와 `POST /auth/refresh`)는 모두 규칙에 들어 있다. 그 밖에 남는 것은 `/actuator/info` 같은 비업무 경로와 명세에 없는 경로뿐이라 인증만 확인하고, README에 규칙 추가를 안내했다.
- 역할 불일치 코드를 커스텀 `AuthorizationManager`가 예외에 담아 넘기는 방식: 경로로 코드가 정해지는 곳이 두 곳뿐이라 처리기에서 경로로 고르는 쪽이 단순하다.
- `requireSelf(account, consumerId)` 같은 범용 본인 확인: 명세에서 소비자 본인 확인이 필요한 자원은 가상 주문뿐이고, 코드 `FORBIDDEN_ORDER`가 주문 전용이다. 다른 자원에 이 코드가 나가면 프론트가 `error.code`로 안내를 잘못 고른다. 주문 전용 이름으로 두었다.
- 다른 기업 자원을 404로 숨기기: 존재 여부도 드러나지 않지만, 명세 오류 표가 403 `FORBIDDEN_COMPANY`를 정해 명세를 따랐다.

## 영향
- 바뀌는 것: backend `common.security`(`RoleAccessRules` 새 파일, `Ownership` 새 파일), `common.config.SecurityConfig`(공개 경로 2개 추가·역할 규칙 적용·403 코드 선택. 작성 당시 `common.security`에 있었고 ROC-152 패키지 정리로 `common/config/`로 옮겼다), `ErrorCode`(3개 추가), README(권한 절).
- 다른 Task: 기능 API는 표의 경로에 만들고, 단건 조회·수정·AI 작업 접수 전에 `Ownership`을 부른다. 목록은 `requireCompany`/`requireConsumer` 값으로 조회한다.
- frontend: 역할이 맞지 않으면 403 `FORBIDDEN`(가상 주문·이벤트는 `CONSUMER_ONLY`), 남의 자원은 `FORBIDDEN_COMPANY`·`FORBIDDEN_ORDER`. `error.code`로 안내를 나눈다.
- 수정해야 할 문서: 백엔드 API 명세서 §3·§13(역할 불일치 코드 선택 규칙, 새 오류 코드 메시지).

## 확인 필요
- API 명세서가 초안이다. 경로가 바뀌면 `RoleAccessRules`·`RoleAccessApiTests`·README 표·이 ADR을 함께 고친다.
- 운영자의 장보기 상품 조회(#25·26) 허용 범위: 명세 §3은 "가능"이지만, 진열(listed) 상품만인지 심사 중·내린 상품까지인지 정하지 않았다. 지금은 경로만 허용한다.
- (해소: ROC-119, [2026-10-29-oauth-social-login.md](2026-10-29-oauth-social-login.md) "가입용 토큰을 받는 경로") `PUT /consumers/me/profile`(#2)은 소비자 역할로 막았다. 가입 흐름(`2026-10-29-consumer-signup-flow.md`)대로 가입용 토큰(signupToken)으로 이 경로를 부르게 되면 accessToken이 아니라 인증·역할 규칙에 걸린다. ROC-119에서 경로나 규칙을 함께 정한다.
  - 정한 것: 이 경로만 accessToken 또는 signupToken을 받고, `RoleAccessRules.SIGNUP_PROFILE_PATH`가 소비자 또는 `SIGNUP`을 `/consumers/me/**`보다 먼저 허용한다. 기업·운영자 accessToken은 403 `FORBIDDEN`이다.
- `POST /auth/logout`(#8)은 명세상 "각 역할"이지만 ROC-109에서 공개로 두었다(쿠키 삭제만 함). 그대로 유지한다.
- `GET /categories/{id}`처럼 명세에 없는 카테고리 하위 경로는 인증만 확인한다.
- 운영자가 기업 등록 건·상품을 직접 조회해야 하는 경우(심사 외) 규칙이 없다. 지금은 심사 API(`/operator/**`)로만 본다.
- `/actuator/info`는 `management.endpoints.web.exposure.include=health,info,prometheus`(prometheus는 ROC-105)로 노출되어 있고, 지금은 로그인한 모든 역할이 볼 수 있다. 노출을 유지할지, 운영자만 볼지, 끌지 정해야 한다.
- 소유 확인(`Ownership`)은 관례로만 강제된다. 기업·소비자 소유 자원을 다루는 기능 API는 완료 기준에 "다른 기업(소비자)의 토큰으로 요청하면 403이고 응답에 상대 데이터가 없다"는 API 테스트를 넣는다. 자원 조회와 소유 확인을 함께 하는 헬퍼는 기능 API가 생긴 뒤 필요하면 정한다.
- 오류 코드 이름은 제안이다. ROC-14(공통 오류 코드 목록 확정)에서 확정한다.
