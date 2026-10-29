Feature: 가상 구매와 주문 내역
  가상 구매는 실제 결제·주문·배송을 일으키지 않는다. 소비자는 본인 가상 주문만 조회한다.
  근거: ADR-009, ADR-012, 요구사항 BR-001·FR-049, 데이터 스키마(virtualOrder·virtualOrderItem)

  Background:
    Given 진열 중인 상품 A의 가격은 3,000원이다

  @TC-SHOP-016 @P0 @BR-001 @AC-08 @BE @todo
  Scenario: 가상 구매를 완료해도 실제 결제는 일어나지 않는다
    Given 소비자 C1이 로그인해 있고
    When C1이 상품 A를 2개 바로 구매하면
    Then 가상 주문이 1건 만들어지고 주문 항목에 상품 A, 3,000원, 수량 2가 저장된다
    And 외부 결제 요청은 0건이다

  # 설계 기법: 동등 분할 (본인 주문 / 타인 주문)
  # 메모: 타인 주문 조회를 403으로 할지 404로 할지는 백엔드 API 명세 확인 필요. 데이터를 주지 않는 것이 핵심
  @TC-SHOP-012 @P0 @FR-049 @NFR-006 @BE @API @E2E @todo
  Scenario: 소비자는 다른 소비자의 가상 주문을 조회할 수 없다
    Given 소비자 C2의 가상 주문 O2가 있고
    And 소비자 C1이 로그인해 있고
    When C1이 주문 O2의 상세를 요청하면
    Then 요청은 거부된다
    And 응답에 주문 O2의 상품·가격·수량이 없다

  @TC-SHOP-012 @P0 @FR-049 @NFR-006 @BE @API @E2E @todo
  Scenario: 소비자의 주문 목록에는 본인 주문만 나온다
    Given 소비자 C1의 가상 주문 O1과 소비자 C2의 가상 주문 O2가 있고
    And 소비자 C1이 로그인해 있고
    When C1이 주문 목록을 조회하면
    Then 목록에는 O1만 있다
