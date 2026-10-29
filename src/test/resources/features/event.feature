Feature: 행동 이벤트 수집
  소비자의 상세 조회·장바구니 담기·가상 구매를 behaviorEvent에 추가만 한다.
  이벤트 ID는 브라우저가 만들고, 같은 ID는 한 번만 저장한다. 소비자 속성은 서버가 프로필에서 채운다.
  근거: ADR-015, 데이터 스키마 behaviorEvent, 백엔드 API 명세(POST /events)

  Background:
    Given 20대 여성 소비자 C1이 로그인해 있고
    And 진열 중인 상품 A의 제시 가격은 3,000원이다

  # 설계 기법: 동등 분할 (이벤트 종류별 대표 행동)
  @TC-EVT-001 @P0 @FR-025 @FR-026 @FR-027 @FR-029 @AC-08 @BE @API @todo
  Scenario Outline: 소비자 행동 하나는 공통 속성과 함께 이벤트 1건으로 저장된다
    When C1이 상품 A에서 <행동> 이벤트를 보내면
    Then 저장된 <이벤트 종류> 이벤트는 1건이다
    And 저장된 이벤트에 이벤트 ID, 소비자 ID, 상품 ID, 제시 가격, 발생 시각, 수신 시각이 모두 있다
    And 저장된 이벤트의 연령대는 20대이고 성별은 여다

    Examples:
      | 행동        | 이벤트 종류      |
      | 상세 조회   | product_view     |
      | 장바구니 담기 | cart_add       |
      | 가상 구매   | virtual_purchase |

  # 메모: 연령대·성별·소비자 ID는 클라이언트 값을 믿지 않는다(ADR-015)
  @TC-EVT-001 @P0 @FR-029 @AC-08 @BE @API @todo
  Scenario: 클라이언트가 보낸 연령대·성별은 무시하고 프로필 값을 저장한다
    When C1이 연령대를 40대, 성별을 남으로 적어 상품 A 상세 조회 이벤트를 보내면
    Then 저장된 이벤트의 연령대는 20대이고 성별은 여다

  # 설계 기법: 경계값 (전송 횟수 1, 2, 3)
  @TC-EVT-003 @P0 @FR-030 @AC-08 @BE @DB @API @todo
  Scenario Outline: 같은 이벤트 ID를 여러 번 보내도 1건만 저장된다
    When C1이 이벤트 ID가 같은 상품 A 상세 조회 이벤트를 <전송 횟수>번 보내면
    Then 그 이벤트 ID로 저장된 이벤트는 1건이다
    And 응답의 중복 건수 합계는 <중복 건수>다

    Examples:
      | 전송 횟수 | 중복 건수 |
      | 1         | 0         |
      | 2         | 1         |
      | 3         | 2         |

  @TC-EVT-003 @P0 @FR-030 @AC-08 @BE @DB @API @todo
  Scenario: 한 묶음 안에 같은 이벤트 ID가 두 번 있어도 1건만 저장된다
    When C1이 같은 이벤트 ID를 두 번 담은 이벤트 묶음을 한 번 보내면
    Then 그 이벤트 ID로 저장된 이벤트는 1건이다
    And 응답의 저장 건수는 1이고 중복 건수는 1이다

  @TC-EVT-003 @P0 @FR-030 @AC-08 @BE @DB @API @todo
  Scenario: 중복으로 다시 보낸 이벤트는 처음 저장된 값을 바꾸지 않는다
    Given C1이 이벤트 ID E1로 상품 A 상세 조회 이벤트를 보냈고
    When C1이 이벤트 ID E1로 발생 시각만 다른 이벤트를 다시 보내면
    Then 이벤트 ID E1의 발생 시각은 처음 보낸 값이다
