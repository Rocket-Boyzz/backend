Feature: 권한 분리
  사용자 식별은 JWT 토큰의 계정 ID와 역할로 한다. URL의 ID는 믿지 않는다.
  기업은 자사 상품과 그 집계 지표·AI 인사이트만 조회한다.
  근거: ADR-008, ADR-009, ADR-011, 화면 흐름도 SCR-034

  # 서버 확인용으로 나눈 시나리오. 접근 권한 없음 화면은 위 시나리오(@FE @E2E)가 확인한다
  # 메모: API 경로는 API 명세 기준. 기업 대시보드는 그 기업의 상품으로 요청한다
  @TC-AUTH-006 @P0 @FR-003 @BE @todo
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

  @TC-AUTH-006 @P0 @FR-003 @BE @todo
  Scenario Outline: 계정 유형에 맞는 API는 요청할 수 있다
    Given <역할> 계정으로 로그인해 있고
    When <기능> API를 요청하면
    Then 응답 상태 코드는 200이다

    Examples:
      | 역할   | 기능                  |
      | 기업   | 기업 대시보드 조회    |
      | 운영자 | 운영자 요청 목록 조회 |

  # 메모: 오류 코드 이름 FORBIDDEN_COMPANY는 제안 단계(ADR-011). 확정되면 고친다
  @TC-AUTH-007 @P0 @FR-003 @BR-006 @AC-10 @NFR-006 @BE @API @todo
  Scenario: 기업 A가 기업 B 상품의 대시보드를 요청하면 거부하고 데이터를 주지 않는다
    Given 기업 A와 기업 B가 있고 상품 B1은 기업 B의 상품이다
    And 기업 A 계정으로 로그인해 있고
    When 상품 B1의 대시보드를 요청하면
    Then 응답 상태 코드는 403이다
    And 오류 코드는 FORBIDDEN_COMPANY다
    And 응답에 상품 B1의 지표가 없다

  @TC-AUTH-007 @P0 @BR-006 @AC-10 @NFR-006 @BE @API @todo
  Scenario: 기업은 자사 상품의 대시보드를 조회할 수 있다
    Given 기업 A와 기업 B가 있고 상품 A1은 기업 A의 상품이다
    And 기업 A 계정으로 로그인해 있고
    When 상품 A1의 대시보드를 요청하면
    Then 응답 상태 코드는 200이다

  @TC-AUTH-009 @P0 @BR-006 @AC-10 @NFR-006 @BE @API @todo
  Scenario: 기업 A가 기업 B 상품의 AI 인사이트를 요청하면 거부하고 AI 서버를 부르지 않는다
    Given 기업 A와 기업 B가 있고 상품 B1은 기업 B의 상품이다
    And 기업 A 계정으로 로그인해 있고
    When 상품 B1의 AI 인사이트를 요청하면
    Then 응답 상태 코드는 403이다
    And 오류 코드는 FORBIDDEN_COMPANY다
    And AI 서버에 인사이트 요청이 가지 않는다

  @TC-AUTH-009 @P0 @BR-006 @AC-10 @NFR-006 @BE @API @todo
  Scenario: 기업 A가 기업 B의 AI 작업 ID로 결과를 조회하면 거부한다
    Given 기업 B가 상품 B1의 AI 인사이트를 요청해 작업 J1이 만들어졌고
    And 기업 A 계정으로 로그인해 있고
    When 작업 J1의 상태를 조회하면
    Then 응답 상태 코드는 403이다
    And 응답에 작업 J1의 결과가 없다
