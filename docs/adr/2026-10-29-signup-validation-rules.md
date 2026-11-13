# 가입 입력 처리 규칙(문서에 없는 부분)

- 상태: 확정(본문 갱신: ROC-108 사업자등록번호 검증 숫자·`POST /companies/bizno-check`, ROC-109 해시 대기 상한·429, 2026-11-10 ROC-246 검증 숫자 검사 철회. 결정을 뒤집은 것이 아니라 더한 것이라 새 파일로 나누지 않고 갱신 줄에 날짜·Task를 적었다)
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-107(후속 ROC-108·ROC-109, 해시 대기 상한은 ROC-109에서 갱신), Confluence 백엔드 API 명세서 §4·§13 · 08 보안 · 공통 ADR-019, `2026-10-29-consumer-signup-flow.md`

## 배경
API 명세서 §4 [초안]은 소비자 프로필·기업 가입의 허용 값과 오류 코드를 정해 두었지만, 재가입, 닉네임 공백·길이, 여러 오류가 겹칠 때의 순서, scrypt 파라미터, 동시 가입 처리는 정하지 않았다.
ROC-107 구현에서 이 부분을 정해야 했다.

## 결정
- 재가입: 같은 provider + providerUid로 다시 가입하면 409 `CONFLICT` "이미 가입된 계정입니다."로 거부한다. 명세상 기존 계정 로그인 대상이다.
- 닉네임이 없거나 공백뿐이면 400 `INVALID_INPUT`, `details.fields`에 `{ "field": "nickname", "reason": "닉네임을 입력해 주세요." }`.
- 닉네임·회사명은 앞뒤 공백을 빼고(strip) 저장한다. 길이 상한은 두지 않는다.
- `providerUid`가 비었으면 서버 내부 오류(500 `INTERNAL_ERROR`)로 본다. 가입용 토큰에서 오는 서버 값이라 사용자가 고칠 수 없다. 예외 메시지에 원문 값을 넣지 않는다.
- 검증 순서(앞에서 걸린 하나만 응답)
  - 소비자: 제공자(`UNSUPPORTED_PROVIDER`) → providerUid(500) → 연령대·성별 누락(`PROFILE_REQUIRED`) → 허용 값(`INVALID_PROFILE_VALUE`) → 닉네임 공백(`INVALID_INPUT`) → 재가입(`CONFLICT`) → 닉네임 중복(`NICKNAME_TAKEN`). 수집 목적 안내가 닉네임 오류보다 먼저 나가게 한다.
  - 기업: 회사명(`COMPANY_NAME_REQUIRED`) → 사업자등록번호(`INVALID_BIZ_REG_NO`) → 아이디(`INVALID_LOGIN_ID`) → 비밀번호 길이(`PASSWORD_TOO_SHORT`) → 비밀번호 확인(`PASSWORD_MISMATCH`) → 아이디 중복(`LOGIN_ID_TAKEN`) → 사업자등록번호 중복(`BIZ_REG_NO_TAKEN`).
- 사업자등록번호: 하이픈만 빼고 숫자 10자리인지 확인한다. 미입력과 형식 오류 모두 400 `INVALID_BIZ_REG_NO`. (2026-10-30 ROC-108에서 갱신: 마지막 자리가 검증 숫자와 맞아야 한다. 앞 9자리 × 가중치 1,3,7,1,3,7,1,3,5의 합에 9번째 자리 × 5의 십의 자리를 더하고 (10 − 합 % 10) % 10이 마지막 자리다. 틀려도 같은 400 `INVALID_BIZ_REG_NO`이고 메시지는 "올바른 사업자등록번호(숫자 10자리)를 입력해 주세요."로 바꿨다. 검증 숫자만 보고, 앞 3자리 세무서 코드(예: `000`)나 실제 등록 여부(국세청 진위 확인, FR-004 Should)는 보지 않는다(사용자 결정).) (2026-11-10 ROC-246에서 철회: 검증 숫자 검사를 뺐다. 요구사항 FR-002는 형식(숫자 10자리)·중복만 확인하고, 검증 숫자가 다른 번호를 화면 1단계가 통과시킨 뒤 최종 가입에서 400이 나서 사용자가 원인을 알 수 없었다. 실제 등록 여부는 국세청 진위 확인 API(FR-004, Should)로 확인하기로 했다(사용자 결정). 지금은 하이픈을 뺀 숫자 10자리만 보고, 아니면 400 `INVALID_BIZ_REG_NO`다. 계산 로직은 ROC-108 커밋에 남아 있다.)
- 가입 1단계 `POST /companies/bizno-check`(ROC-108, 사용자 결정으로 이 Task에 포함): 요청 `{ name, bizRegNo }`, 200 `{ available: true, maskedBizRegNo }`. 가입과 같은 순서·코드로 회사명 → 형식(숫자 10자리, ROC-246부터 검증 숫자는 보지 않음) → 중복(409 `BIZ_REG_NO_TAKEN`)을 보고, 계정은 만들지 않는다. 가입할 수 없는 번호는 오류로 알리므로 `available`은 언제나 true다. 가입(`POST /companies`)에서 다시 확인한다.
- 비밀번호 해시
  - scrypt `SCryptPasswordEncoder.defaultsForSpringSecurity_v5_8()`: N=2^16, r=8, p=1, 키 32바이트, 솔트 16바이트(해시 하나에 메모리 약 64MiB).
  - 동시에 계산하는 해시 수를 `rocket.password-hash.max-concurrent`(기본 4)로 제한한다. 넘으면 공정 Semaphore로 순서대로 최대 `rocket.password-hash.max-wait`(기본 5초) 기다리고, 넘으면 429 `TOO_MANY_REQUESTS`("요청이 많아 잠시 후 다시 시도해 주세요.", 공통 상태 표의 429 요청 횟수 초과)로 거부한다. 가입·로그인 모두 `common.security.PasswordHasher`를 쓴다. (2026-10-29 ROC-109에서 갱신: 처음에는 대기 상한이 없었다.)
  - 해시는 DB 트랜잭션 밖에서 계산하고, 저장은 짧은 트랜잭션(insert)으로 한다.
- 중복: 서비스가 먼저 조회로 확인하고, 그 뒤 동시에 들어온 요청은 DB UNIQUE 위반을 제약 이름(`consumer_nickname_key`, `consumerIdentity_provider_providerUid_key`, `company_loginId_key`, `company_bizRegNo_key`)으로 구분해 위 업무 코드로 바꾼다. 다른 제약 위반은 500.
- Hikari `logServerErrorDetail=false`를 전역으로 둔다. PostgreSQL 오류의 Detail(`Key ("bizRegNo")=(…)`)에 사업자등록번호 원문이 실려 Hibernate 경고 로그에 남는 것을 막는다(§13, ADR-019).

## 고려한 대안
- 닉네임 공백에 새 오류 코드(예: `NICKNAME_REQUIRED`) 추가: 명세에 없는 코드를 만들지 않기로 해 공통 `INVALID_INPUT`을 썼다.
- 재가입을 가입 성공(기존 계정 반환)으로 처리: 가입과 로그인의 경계가 흐려지고, 다른 닉네임·프로필을 보낸 요청을 조용히 무시하게 되어 고르지 않았다.
- 해시 동시 계산이 꽉 찼을 때 상한 없이 대기: 요청이 몰리면 대기 스레드가 끝없이 쌓여 ROC-109에서 대기 상한 + 429로 바꿨다(사용자 결정).
- 제약 위반 로그만 끄기(`SqlExceptionHelper` 로그 레벨 OFF): 다른 SQL 오류의 기록까지 사라져 고르지 않았다.

## 영향
- 바뀌는 것: backend `ConsumerSignupService`, `CompanySignupService`, `PasswordHasher`, `ErrorCode`, `application.properties`(`logServerErrorDetail`, `rocket.password-hash.max-concurrent`).
- `logServerErrorDetail=false`의 대가: 다른 DB 오류의 세부 정보도 예외·로그에서 빠진다. 제약 이름과 기본 메시지는 남는다.
- 수정해야 할 문서: 백엔드 API 명세서 §4 오류 표(재가입 `CONFLICT`, 닉네임 공백 `INVALID_INPUT`, 사업자등록번호 미입력)
- 후속 작업: ROC-108(검증 숫자·가입 1단계 확인 API, 2026-10-30 완료), ROC-109(로그인에서 `PasswordHasher.matches` 사용)

## 확인 필요
- 닉네임 길이·허용 문자 규칙.
- `POST /companies/bizno-check`는 비회원이 부르므로 번호를 바꿔 가며 가입 여부를 알아볼 수 있다(명세가 정한 동작). 요청 횟수 제한은 로그인 무차별 대입 제한과 함께 정한다.
- 운영 서버 메모리·부하에 맞춘 동시 수·대기 상한 값. `TOO_MANY_REQUESTS` 이름은 제안이다.
- 오류 코드 이름은 제안이다. ROC-14(공통 오류 코드 목록 확정)에서 확정한다.
