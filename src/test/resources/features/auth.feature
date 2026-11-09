Feature: 권한 분리
  사용자 식별은 JWT 토큰의 계정 ID와 역할로 한다. URL의 ID는 믿지 않는다.
  기업은 자사 상품과 그 집계 지표·AI 인사이트만 조회한다.
  근거: ADR-008, ADR-009, ADR-011, 화면 흐름도 SCR-034

  # 설계 기법: 동등 분할 (연령대 5구간 × 성별 2개의 대표값. 5구간을 모두 한 번씩 쓴다)
  # 메모: 5구간(10대~50대+)은 ADR-027(제안)과 backend V4 마이그레이션 기준이다. 요구사항 원문 FR-001은 6구간이라 문서 갱신 필요
  # 메모: "소셜 로그인으로 처음 온 소비자"는 OAuth 확인 뒤 가입용 토큰(signupToken)만 받은 상태다. 가입 완료는 PUT /consumers/me/profile(backend ADR 2026-10-29-consumer-signup-flow)
  @TC-AUTH-001 @P1 @FR-001 @BE @API @todo
  Scenario Outline: 소비자가 연령대와 성별을 고르면 가입이 끝나고 고른 값이 저장된다
    Given 소셜 로그인으로 처음 온 소비자이고
    When 닉네임과 연령대 <연령대>, 성별 <성별>로 가입을 완료하면
    Then 응답 상태 코드는 200이다
    And 저장된 소비자의 연령대는 <연령대>이고 성별은 <성별>이다

    Examples:
      | 연령대 | 성별 |
      | 10대   | 여   |
      | 20대   | 남   |
      | 30대   | 여   |
      | 40대   | 남   |
      | 50대+  | 여   |

  # 설계 기법: 동등 분할 (5구간 밖의 연령대 / 화면 표기를 값으로 보냄)
  # 메모: 오류 코드 INVALID_PROFILE_VALUE는 backend 구현값(ErrorCode). 50대·60세 이상은 원문 6구간 값이고 50대+로 합쳐졌다. 성별 값은 여·남이고 여성·남성은 화면 표기다
  @TC-AUTH-001 @P1 @FR-001 @BE @API @todo
  Scenario Outline: 5구간에 없는 연령대나 정해진 값이 아닌 성별로 가입을 완료하면 거부한다
    Given 소셜 로그인으로 처음 온 소비자이고
    When 닉네임과 연령대 <연령대>, 성별 <성별>로 가입을 완료하면
    Then 응답 상태 코드는 400이다
    And 오류 코드는 INVALID_PROFILE_VALUE다

    Examples:
      | 연령대   | 성별 |
      | 50대     | 여   |
      | 60세 이상 | 남   |
      | 30대     | 여성 |

  # 설계 기법: 동등 분할 (연령대만 없음 / 성별만 없음 / 둘 다 없음)
  # 메모: 오류 코드·문구는 backend 구현값(ErrorCode.PROFILE_REQUIRED). 연령대·성별 누락은 닉네임 공백보다 먼저 검사해 수집 목적 안내가 먼저 나간다(backend ADR 2026-10-29-signup-validation-rules)
  @TC-AUTH-002 @P1 @FR-001 @BE @API @todo
  Scenario Outline: 연령대나 성별을 고르지 않고 가입을 완료하면 거부하고 수집 목적을 알린다
    Given 소셜 로그인으로 처음 온 소비자이고
    When 닉네임과 연령대 <연령대>, 성별 <성별>로 가입을 완료하면
    Then 응답 상태 코드는 400이다
    And 오류 코드는 PROFILE_REQUIRED다
    And 오류 메시지에 수집 목적 "기업 분석에 집계 단위로만 사용합니다."가 있다
    And 소비자 계정은 만들어지지 않는다

    Examples:
      | 연령대 | 성별 |
      | 없음   | 여   |
      | 30대   | 없음 |
      | 없음   | 없음 |

  # 설계 기법: 동등 분할 (하이픈 없음 / 하이픈 있음)
  # 메모: 사업자등록번호는 테스트가 검증 숫자가 맞는 가짜 번호를 새로 만든다. 회사명·아이디·비밀번호는 규칙에 맞는 값이고 아이디는 매번 새 값이다
  # 메모: backend는 하이픈을 빼고 숫자 10자리만 저장하고 응답에는 가린 번호(123-45-*****)만 준다. 보관 방식(S-02)은 미확정
  @TC-AUTH-003 @P1 @FR-002 @BE @API @todo
  Scenario Outline: 기업은 형식이 맞는 사업자등록번호로 가입할 수 있고 응답에는 가린 번호만 있다
    Given 아직 가입되지 않은 사업자등록번호가 있고
    When 그 번호를 <입력 모양>으로 넣어 기업 가입을 요청하면
    Then 응답 상태 코드는 201이다
    And 응답에는 사업자등록번호 원문이 없고 앞 5자리만 보이는 가린 번호가 있다

    Examples:
      | 입력 모양                       |
      | 숫자 10자리 그대로              |
      | 하이픈을 넣은 000-00-00000 모양 |

  # 설계 기법: 동등 분할 (자릿수 부족 / 초과 / 문자 포함 / 미입력 / 검증 숫자 틀림)
  # 메모: 오류 코드 INVALID_BIZ_REG_NO는 backend 구현값. 1단계 번호 확인(POST /companies/bizno-check)도 같은 규칙이다
  # 메모: 마지막 행(검증 숫자 틀림)은 backend가 ROC-108에서 더한 규칙이다(1234567890의 검증 숫자는 1). FR-002는 "형식(10자리)·중복만"이라 검증 숫자를 형식으로 볼지 확인 필요
  @TC-AUTH-004 @P1 @FR-002 @BE @API @todo
  Scenario Outline: 사업자등록번호가 숫자 10자리 형식이 아니면 기업 가입을 거부한다
    When 사업자등록번호 <사업자등록번호>로 기업 가입을 요청하면
    Then 응답 상태 코드는 400이다
    And 오류 코드는 INVALID_BIZ_REG_NO다
    And 기업 계정은 만들어지지 않는다

    Examples:
      | 사업자등록번호 |
      | 123456789      |
      | 12345678901    |
      | 12345678ab     |
      | 빈 값          |
      | 1234567890     |

  # 설계 기법: 동등 분할 (가입 / 1단계 번호 확인, 하이픈 유무)
  # 메모: 오류 코드 BIZ_REG_NO_TAKEN은 backend 구현값. 비회원이 번호 확인으로 가입 여부를 알아볼 수 있는 점은 backend ADR 「확인 필요」에 있다
  @TC-AUTH-005 @P1 @FR-002 @BE @API @todo
  Scenario Outline: 이미 가입된 사업자등록번호로 가입하거나 번호 확인을 요청하면 거부한다
    Given 사업자등록번호로 이미 가입한 기업이 있고
    When 그 번호를 <입력 모양>으로 넣어 <요청>을 요청하면
    Then 응답 상태 코드는 409이다
    And 오류 코드는 BIZ_REG_NO_TAKEN다

    Examples:
      | 입력 모양                       | 요청                |
      | 숫자 10자리 그대로              | 기업 가입           |
      | 하이픈을 넣은 000-00-00000 모양 | 기업 가입           |
      | 숫자 10자리 그대로              | 사업자등록번호 확인 |

  # 설계 기법: 상태 변화 (동시 요청). 서비스 확인 뒤 동시에 들어온 요청은 company_bizRegNo_key UNIQUE 위반을 BIZ_REG_NO_TAKEN으로 바꾼다(backend ADR 2026-10-29-signup-validation-rules)
  @TC-AUTH-005 @P1 @FR-002 @BE @DB @todo
  Scenario: 같은 사업자등록번호로 동시에 가입을 요청해도 기업 계정은 하나만 만들어진다
    Given 아직 가입되지 않은 사업자등록번호가 있고
    When 그 번호로 아이디가 서로 다른 기업 가입을 동시에 2번 요청하면
    Then 한 요청은 201, 다른 요청은 409 BIZ_REG_NO_TAKEN으로 응답하고
    And 그 번호로 저장된 기업 계정은 1건이다

  # 서버 확인용으로 나눈 시나리오. 접근 권한 없음 화면은 위 시나리오(@FE @E2E)가 확인한다
  # 메모: API 경로는 API 명세 기준. 기업 대시보드는 그 기업의 상품으로 요청한다
  @TC-AUTH-006 @P0 @FR-003 @BE
  Scenario Outline: 계정 유형에 맞지 않는 API를 요청하면 거부한다
    Given <역할> 계정으로 로그인해 있고
    When <기능> API를 요청하면
    Then 응답 상태 코드는 403이다

    Examples:
      | 역할   | 기능                  |
      | 소비자 | 기업 대시보드 조회    |
      | 소비자 | 운영자 요청 목록 조회 |
      | 기업   | 운영자 요청 목록 조회 |
      | 운영자 | 기업 대시보드 조회    |

  @TC-AUTH-006 @P0 @FR-003 @BE
  Scenario Outline: 계정 유형에 맞는 API는 요청할 수 있다
    Given <역할> 계정으로 로그인해 있고
    When <기능> API를 요청하면
    Then 응답 상태 코드는 200이다

    Examples:
      | 역할   | 기능                  |
      | 기업   | 기업 대시보드 조회    |
      | 운영자 | 운영자 요청 목록 조회 |

  # 메모: 오류 코드 이름 FORBIDDEN_COMPANY는 제안 단계(ADR-011). 확정되면 고친다
  @TC-AUTH-007 @P0 @FR-003 @BR-006 @AC-10 @NFR-006 @BE @API
  Scenario: 기업 A가 기업 B 상품의 대시보드를 요청하면 거부하고 데이터를 주지 않는다
    Given 기업 A와 기업 B가 있고 상품 B1은 기업 B의 상품이다
    And 기업 A 계정으로 로그인해 있고
    When 상품 B1의 대시보드를 요청하면
    Then 응답 상태 코드는 403이다
    And 오류 코드는 FORBIDDEN_COMPANY다
    And 응답에 상품 B1의 지표가 없다

  @TC-AUTH-007 @P0 @BR-006 @AC-10 @NFR-006 @BE @API
  Scenario: 기업은 자사 상품의 대시보드를 조회할 수 있다
    Given 기업 A와 기업 B가 있고 상품 A1은 기업 A의 상품이다
    And 기업 A 계정으로 로그인해 있고
    When 상품 A1의 대시보드를 요청하면
    Then 응답 상태 코드는 200이다

  # 기준: 소비자에게서 받는 속성은 연령대·성별뿐이고 실제 소득·구매력은 받지 않는다(BR-011, NFR-007, ADR-018). 구매력 단정 문장은 TC-AI-008, LLM에 개인 단위 데이터를 넘기지 않는 것은 TC-AI-010이 본다
  # 메모: 지금 backend는 가입 요청의 모르는 항목을 무시하고 저장하지 않는다(Spring 기본). 400으로 거부하기로 하면 Then을 고친다
  @TC-AUTH-008 @P1 @BR-011 @NFR-007 @BE @API @todo
  Scenario: 소비자 가입 요청에 소득·구매력 항목을 더해 보내도 저장하지 않는다
    Given 소셜 로그인으로 처음 온 소비자이고
    When 닉네임과 연령대 30대, 성별 여에 월 소득·구매력 항목을 더해 가입을 완료하면
    Then 응답 상태 코드는 200이다
    And 저장된 소비자 정보에 소득·구매력 값이 없다

  # 메모: 닉네임(소비자가 직접 입력)과 로그인 수단(consumerIdentity의 provider·providerUid)은 계정 식별용이라 소비자 속성으로 보지 않았다. NFR-007 "연령대·성별만"에 닉네임이 들어가는지 확인 필요
  @TC-AUTH-008 @P1 @BR-011 @NFR-007 @DB @todo
  Scenario: 소비자 계정과 행동 이벤트 테이블에 저장하는 소비자 속성은 연령대·성별뿐이다
    When 소비자 계정 테이블과 행동 이벤트 테이블의 컬럼을 보면
    Then 소비자 속성 컬럼은 ageGroup과 gender뿐이다
    And 소득·구매력·생년월일·연락처·주소·이메일 컬럼은 없다

  @TC-AUTH-009 @P0 @BR-006 @AC-10 @NFR-006 @BE @API
  Scenario: 기업 A가 기업 B 상품의 AI 인사이트를 요청하면 거부하고 AI 서버를 부르지 않는다
    Given 기업 A와 기업 B가 있고 상품 B1은 기업 B의 상품이다
    And 기업 A 계정으로 로그인해 있고
    When 상품 B1의 AI 인사이트를 요청하면
    Then 응답 상태 코드는 403이다
    And 오류 코드는 FORBIDDEN_COMPANY다
    And AI 서버에 인사이트 요청이 가지 않는다

  @TC-AUTH-009 @P0 @BR-006 @AC-10 @NFR-006 @BE @API
  Scenario: 기업 A가 기업 B의 AI 작업 ID로 결과를 조회하면 거부한다
    Given 기업 B가 상품 B1의 AI 인사이트를 요청해 작업 J1이 만들어졌고
    And 기업 A 계정으로 로그인해 있고
    When 작업 J1의 상태를 조회하면
    Then 응답 상태 코드는 403이다
    And 응답에 작업 J1의 결과가 없다

  # ── 자사 상품 목록 GET /company/products (backend ROC-194) ──
  # 기준: 기업은 토큰의 계정 ID로만 정하고 경로·쿼리에 기업 ID를 받지 않는다. 다른 기업 상품, 기업과 연결되지 않은 기존 상품, 승인 전 등록 건은 나오지 않는다
  #   (ADR-009, backend ADR 2026-11-04-company-product-list). 순서(listedAt 내림차순)와 커서 페이지는 여기서 보지 않는다
  # 설계 기법: 동등 분할 (자사 상품 / 다른 기업 상품)
  @TC-AUTH-010 @P0 @BR-006 @NFR-006 @BE @API @todo
  Scenario: 자사 상품 목록에는 다른 기업의 상품이 나오지 않는다
    Given 기업 A와 기업 B가 있고 상품 B1은 기업 B의 상품이다
    And 기업 A의 진열 중인 상품 A1이 있고
    And 기업 A 계정으로 로그인해 있고
    When 자사 상품 목록 조회 API를 요청하면
    Then 응답 상태 코드는 200이다
    And 목록에는 다음 상품만 있다
      | 상품 | 상태   | 내린 시각 |
      | A1   | listed | null      |

  # 설계 기법: 동등 분할 (진열 중 / 내림). 내린 상품도 데이터를 지우지 않고(FR-048) 상태 hidden과 내린 시각으로 목록에 나온다
  @TC-AUTH-010 @P1 @FR-048 @BE @API @todo
  Scenario: 자사 상품 목록에는 진열 중인 상품과 내린 상품이 함께 나온다
    Given 기업 A의 진열 중인 상품 A1이 있고
    And 기업 A가 상품 A2를 진열했다가 내렸고
    And 기업 A 계정으로 로그인해 있고
    When 자사 상품 목록 조회 API를 요청하면
    Then 응답 상태 코드는 200이다
    And 목록에는 다음 상품만 있다
      | 상품 | 상태   | 내린 시각 |
      | A1   | listed | null      |
      | A2   | hidden | 있음      |

  # 설계 기법: 동등 분할 (기업이 아닌 계정 유형). 문장은 TC-AUTH-006과 같다
  # TC-AUTH-006 Examples에 행을 더하지 않고 나눴다. backend에서 구현된 시나리오라 행을 더하면 복사본이 연결 코드 없이 바로 실패한다
  @TC-AUTH-010 @P0 @FR-003 @BE @API @todo
  Scenario Outline: 기업이 아닌 계정이 자사 상품 목록을 요청하면 거부한다
    Given <역할> 계정으로 로그인해 있고
    When 자사 상품 목록 조회 API를 요청하면
    Then 응답 상태 코드는 403이다

    Examples:
      | 역할   |
      | 소비자 |
      | 운영자 |
