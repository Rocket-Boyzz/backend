Feature: 가상 구매와 주문 내역
  가상 구매는 실제 결제·주문·배송을 일으키지 않는다. 소비자는 본인 가상 주문만 조회한다.
  근거: ADR-009, ADR-012, 요구사항 BR-001·FR-049, 데이터 스키마(virtualOrder·virtualOrderItem)

  Background:
    Given 진열 중인 상품 A의 가격은 3,000원이다

  @TC-SHOP-016 @P0 @BR-001 @AC-08 @BE
  Scenario: 가상 구매를 완료해도 실제 결제는 일어나지 않는다
    Given 소비자 C1이 로그인해 있고
    When C1이 상품 A를 2개 바로 구매하면
    Then 가상 주문이 1건 만들어지고 주문 항목에 상품 A, 3,000원, 수량 2가 저장된다
    And 외부 결제 요청은 0건이다

  # 설계 기법: 동등 분할 (본인 주문 / 타인 주문)
  # 메모: 타인 주문 조회를 403으로 할지 404로 할지는 백엔드 API 명세 확인 필요. 데이터를 주지 않는 것이 핵심
  @TC-SHOP-012 @P0 @FR-049 @NFR-006 @BE @API
  Scenario: 소비자는 다른 소비자의 가상 주문을 조회할 수 없다
    Given 소비자 C2의 가상 주문 O2가 있고
    And 소비자 C1이 로그인해 있고
    When C1이 주문 O2의 상세를 요청하면
    Then 요청은 거부된다
    And 응답에 주문 O2의 상품·가격·수량이 없다

  @TC-SHOP-012 @P0 @FR-049 @NFR-006 @BE @API
  Scenario: 소비자의 주문 목록에는 본인 주문만 나온다
    Given 소비자 C1의 가상 주문 O1과 소비자 C2의 가상 주문 O2가 있고
    And 소비자 C1이 로그인해 있고
    When C1이 주문 목록을 조회하면
    Then 목록에는 O1만 있다

  # 설계 기법: 상태 변화 (주문 뒤 상품 가격이 바뀜)
  # 기준: 주문 항목은 주문 당시 상품명·가격·수량을 저장한다(FR-049, 데이터 스키마 virtualOrderItem)
  # 메모: 진열 중 가격을 바꾸는 화면 경로가 없으면 시험 준비 단계에서 상품 가격을 직접 바꾼다
  @TC-SHOP-011 @P1 @FR-049 @BE @API @todo
  Scenario: 주문 상세에는 주문 당시 상품명·가격·수량이 그대로 나온다
    Given 소비자 C1이 상품 A를 2개 바로 구매한 가상 주문 O1이 있고
    And 그 뒤 상품 A의 가격이 3,500원으로 바뀌었고
    And 소비자 C1이 로그인해 있고
    When C1이 주문 O1의 상세를 요청하면
    Then 주문 항목은 상품 A, 3,000원, 수량 2다

  # 설계 기법: 경계값 (카테고리당 50개, 100개)
  # 기준: 식품 아래 카테고리 5개(depth 2, backend V12 카테고리 시드). 기존 상품은 기업과 연결하지 않는다(스키마 CHECK)
  # 메모: 기존 상품 적재 도구·데이터가 개발 레포에 없다(backend ADR 2026-11-06-category-seed는 "기존 상품 적재 데이터"만 언급). 시험 환경 시드가 아니라 실제 적재 결과로 확인하며, 어느 레포·누가 확인할지 정해야 한다. 수집 방식·갱신 기준은 미정(project-context 13장)
  @TC-SHOP-001 @P1 @FR-022 @DB @todo
  Scenario: 기존 상품은 식품 카테고리 5개마다 50개 이상 100개 이하로 적재된다
    Given 기존 상품 적재가 끝났고
    When 카테고리별 진열 중인 기존 상품 수를 세면
    Then 식품 아래 카테고리 5개의 기존 상품 수는 모두 50개 이상 100개 이하다
    And 기업과 연결된 기존 상품은 0개다

  # 설계 기법: 동등 분할 (정제 규칙마다 걸러야 할 상품 1종)
  # 기준: 낱개 상품만 진열하고 묶음 상품은 제외한다(project-context 11-1 상품 옵션)
  # 메모: "중복"을 상품명·용량이 같은 것으로 볼지, 원본 쇼핑몰 상품 번호로 볼지 정해지지 않았다. 적재 데이터에 원본 번호가 남는지 확인 필요
  @TC-SHOP-015 @P1 @FR-022 @DB @todo
  Scenario Outline: 정제한 기존 상품에는 걸러야 할 상품이 남지 않는다
    Given 기존 상품 적재가 끝났고
    When 진열 중인 기존 상품에서 <걸러야 할 상품>을 찾으면
    Then 찾은 상품은 0개다

    Examples:
      | 걸러야 할 상품                     |
      | 상품명과 용량·구성이 같은 중복 상품 |
      | 가격이 없거나 0원 이하인 상품       |
      | 용량·구성이 비어 있는 상품          |
      | 여러 개를 묶은 구성 상품            |

  # 기준: 기존 상품은 상품명·가격·카테고리만 원본에서 쓰고, 이미지·상세 설명은 자체 제작한다(BR-004).
  #       자체 제작 이미지는 productImage.imageType = internal(스키마)
  # 메모: 설명이 원본 쇼핑몰 문구를 그대로 옮기지 않았는지는 자동으로 볼 수 없어 표본 대조(수동)로 확인한다. 표본 크기 정해야 함
  @TC-SHOP-017 @P1 @BR-004 @DB @todo
  Scenario: 기존 상품의 대표 이미지와 설명은 서비스가 만든 것이다
    Given 기존 상품 적재가 끝났고
    When 진열 중인 기존 상품의 대표 이미지와 설명을 확인하면
    Then 모든 기존 상품의 대표 이미지 종류는 internal이다
    And 설명이 비어 있는 기존 상품은 0개다

  # 메모: test-data/seed.sql에는 테스트 상품(upcoming)이 없다. E2E를 돌리려면 승인된 테스트 상품 시드가 필요하다
  # 메모: 소비자 화면에서 기존 상품과 테스트 상품을 구분해 표시하는지는 정해지지 않았다(테스트 상품은 브랜드명 없이 진열, project-context 11-1)
  @TC-SHOP-002 @P1 @FR-023 @BE @FE @E2E @todo
  Scenario: 장보기 상품 목록에 기존 상품과 테스트 상품이 함께 나온다
    Given 진열 중인 기존 상품 B와 진열 중인 테스트 상품 T가 같은 카테고리에 있고
    And 소비자 C1이 로그인해 있고
    When C1이 장보기 상품 목록을 보면
    Then 목록에 상품 B와 상품 T가 모두 있다

  # 설계 기법: 동등 분할 (중분류 / 세부 카테고리 / 다른 중분류)
  # 기준: categoryId는 그 카테고리와 하위 카테고리 상품을 모두 돌려준다(backend ADR 2026-11-02-shopping-search)
  @TC-SHOP-003 @P1 @FR-024 @BE @todo
  Scenario Outline: 카테고리로 검색하면 그 카테고리와 하위 카테고리 상품만 나온다
    Given 중분류 M 아래 세부 카테고리 S1에 상품 B가, 세부 카테고리 S2에 상품 C가 있고
    And 다른 중분류 N 아래에 상품 D가 있고
    And 소비자 C1이 로그인해 있고
    When C1이 카테고리 <카테고리>로 상품을 검색하면
    Then 검색 결과는 <검색 결과>이다

    Examples:
      | 카테고리 | 검색 결과 |
      | M        | B, C      |
      | S1       | B         |
      | N        | D         |

  # 설계 기법: 동등 분할 (상품명 일치 / 키워드 일치 / 대소문자 / 일치 없음)
  # 기준: keyword는 상품명 또는 keywords 원소에 부분 일치, 대소문자 무시(backend ADR 2026-11-02-shopping-search)
  @TC-SHOP-004 @P1 @FR-024 @BE @todo
  Scenario Outline: 키워드로 검색하면 상품명이나 키워드에 검색어가 있는 상품만 나온다
    Given 상품 B의 이름은 "QA 감자칩"이고 키워드는 없고
    And 상품 C의 이름은 "QA 옥수수칩"이고 키워드에 "감자맛"이 있고
    And 상품 D의 이름은 "QA Apple 주스"이고 키워드는 없고
    And 소비자 C1이 로그인해 있고
    When C1이 키워드 "<검색어>"로 상품을 검색하면
    Then 검색 결과는 <검색 결과>이다

    Examples:
      | 검색어 | 검색 결과 |
      | 감자   | B, C      |
      | 옥수수 | C         |
      | apple  | D         |
      | 수박   | 상품 없음 |

  # 설계 기법: 경계값 (검색어 50자, 51자)
  # 메모: 50자 상한과 오류 코드는 backend 구현값(ADR 2026-11-02-shopping-search, 앞뒤 공백을 뺀 코드 포인트 수). 요구사항 문서에는 없다
  @TC-SHOP-004 @P2 @FR-024 @BE @todo
  Scenario Outline: 검색어가 50자를 넘으면 검색을 거부한다
    Given 소비자 C1이 로그인해 있고
    When C1이 <글자 수>자 키워드로 상품을 검색하면
    Then 응답 상태 코드는 <상태 코드>이다

    Examples:
      | 글자 수 | 상태 코드 |
      | 50      | 200       |
      | 51      | 400       |

  @TC-SHOP-005 @P1 @FR-025 @BE @todo
  Scenario: 상품 상세 응답에 상품명·가격·용량/구성·소개문·대표 이미지가 있다
    Given 소비자 C1이 로그인해 있고
    When C1이 상품 A의 상세를 요청하면
    Then 응답의 가격은 3,000원이다
    And 응답에 상품명, 용량/구성, 소개문, 대표 이미지 주소가 모두 있다

  # 설계 기법: 기대값 재계산 (3,000원 × 2 + 4,500원 × 1 = 10,500원)
  # 기준: 가격·합계는 서버가 진열 중인 상품 가격으로 계산한다(backend ADR 2026-10-29-virtual-order-api)
  @TC-SHOP-008 @P1 @FR-026 @BE @DB @todo
  Scenario: 장바구니 상품을 가상 결제하면 장바구니 경로 가상 주문이 1건 만들어진다
    Given 진열 중인 상품 B의 가격은 4,500원이고
    And 소비자 C1이 로그인해 있고
    When C1이 장바구니의 상품 A 2개와 상품 B 1개를 가상 결제하면
    Then 구매 경로가 장바구니인 가상 주문이 1건 만들어지고
    And 주문 항목에 상품 A 3,000원 수량 2와 상품 B 4,500원 수량 1이 저장된다
    And 주문 합계는 10,500원이다

  # 설계 기법: 동등 분할 (클라이언트가 보낸 가격을 믿지 않음)
  # 기준: 서버는 요청 본문의 price·productName 등을 읽지 않는다(backend ADR 2026-11-02-virtual-order-idempotency 요청 해시)
  @TC-SHOP-009 @P0 @FR-026 @BE @DB @todo
  Scenario: 바로 구매 주문 항목에는 클라이언트가 보낸 값이 아니라 주문 당시 상품명·가격이 저장된다
    Given 소비자 C1이 로그인해 있고
    When C1이 가격을 100원, 상품명을 "가짜 상품"으로 적어 상품 A를 1개 바로 구매하면
    Then 구매 경로가 바로 구매인 가상 주문이 1건 만들어지고
    And 주문 항목에 상품 A의 상품명과 3,000원, 수량 1이 저장된다

  # 설계 기법: 경계값 (주문 수량 1-99, 스키마 CHECK)
  # 메모: 오류 코드 INVALID_QUANTITY는 backend 구현값(ADR 2026-10-29-virtual-order-api)
  @TC-SHOP-009 @P1 @FR-026 @BE @DB @todo
  Scenario Outline: 주문 수량이 1개부터 99개까지가 아니면 가상 주문을 만들지 않는다
    Given 소비자 C1이 로그인해 있고
    When C1이 상품 A를 <수량>개 바로 구매하면
    Then 응답 상태 코드는 <상태 코드>이다
    And C1의 가상 주문은 <주문 수>건이다

    Examples:
      | 수량 | 상태 코드 | 주문 수 |
      | 0    | 400       | 0       |
      | 1    | 201       | 1       |
      | 99   | 201       | 1       |
      | 100  | 400       | 0       |

  # 설계 기법: 결정 테이블 (키 같음/다름 × 본문 같음/다름)
  # 기준: 같은 키·같은 본문은 처음 201 응답을 재생, 같은 키·다른 본문은 409 CONFLICT, 다른 키는 반복 구매로 새 주문(backend ADR 2026-11-02-virtual-order-idempotency)
  @TC-SHOP-010 @P0 @FR-026 @BE @DB @todo
  Scenario Outline: 같은 Idempotency-Key로 다시 주문하면 새 주문을 만들지 않는다
    Given 소비자 C1이 로그인해 있고
    And C1이 Idempotency-Key K1로 상품 A를 2개 바로 구매했고
    When C1이 Idempotency-Key <두 번째 키>로 상품 A를 <두 번째 수량>개 바로 구매하면
    Then 응답 상태 코드는 <상태 코드>이다
    And C1의 가상 주문은 <주문 수>건이다

    Examples:
      | 두 번째 키 | 두 번째 수량 | 상태 코드 | 주문 수 |
      | K1         | 2            | 201       | 1       |
      | K1         | 3            | 409       | 1       |
      | K2         | 2            | 201       | 2       |

  @TC-SHOP-010 @P0 @FR-026 @BE @DB @todo
  Scenario: 같은 Idempotency-Key로 다시 주문하면 처음 주문을 그대로 돌려준다
    Given 소비자 C1이 로그인해 있고
    And C1이 Idempotency-Key K1로 상품 A를 2개 바로 구매했고
    When C1이 같은 Idempotency-Key K1로 다시 구매를 요청하면
    Then 응답의 주문 ID와 주문번호는 처음 주문과 같다

  # 메모: 오류 코드 INVALID_INPUT은 backend 구현값(ADR 2026-11-02-virtual-order-idempotency, 헤더 필수)
  @TC-SHOP-010 @P1 @FR-026 @BE @DB @todo
  Scenario: Idempotency-Key 없이 주문하면 거부하고 주문을 만들지 않는다
    Given 소비자 C1이 로그인해 있고
    When C1이 Idempotency-Key 없이 상품 A를 1개 바로 구매하면
    Then 응답 상태 코드는 400이다
    And 오류 코드는 INVALID_INPUT다
    And C1의 가상 주문은 0건이다
