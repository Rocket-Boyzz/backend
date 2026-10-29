Feature: 진열 요청과 운영자 승인
  기업은 최신 수정본의 최신 내용 검사가 pass일 때만 진열 요청할 수 있다.
  테스트 상품은 운영자가 승인하기 전까지 장보기에 보이지 않고 행동 이벤트도 받지 않는다.
  근거: ADR-006, ADR-017, 데이터 스키마(productDraft·productRevision·productCheck·productReview)

  Background:
    Given 기업 K 계정으로 로그인해 있고
    And 기업 K의 테스트 상품 등록 건 D1이 있다

  # 설계 기법: 결정 테이블 (최신 수정본의 최신 검사 결과)
  # 메모: 금지어(브랜드명·상표) 목록과 관리 위치는 미정(S-10). 예시는 요구사항 문서의 금지어를 쓴다
  @TC-REG-006 @P0 @FR-017 @AIR-004 @BE @E2E @todo
  Scenario Outline: 최신 수정본의 최신 검사를 통과해야 진열 요청할 수 있다
    Given D1의 최신 수정본에 대한 최신 내용 검사 결과가 <검사 결과>이고
    When 기업 K가 D1의 진열을 요청하면
    Then 진열 요청은 <요청 결과>다

    Examples:
      | 검사 결과 | 요청 결과 |
      | pass      | 접수됨    |
      | fail      | 거부됨    |

  @TC-REG-006 @P0 @FR-017 @AIR-004 @BE @E2E @todo
  Scenario: 이전 수정본이 검사를 통과했어도 최신 수정본이 통과하지 못하면 진열 요청할 수 없다
    Given D1의 첫 번째 수정본은 내용 검사를 통과했고
    And D1의 두 번째 수정본 소개문에 "신라면보다 맛있는"이 들어가 내용 검사에 실패했고
    When 기업 K가 D1의 진열을 요청하면
    Then 진열 요청은 거부됨이다

  # 설계 기법: 상태 전이 (draft → pending → approved / rejected)
  @TC-REG-007 @P0 @FR-017 @BR-002 @AC-07 @BE @FE @E2E @todo
  Scenario Outline: 운영자 승인 전 상품은 장보기에 보이지 않는다
    Given D1의 상태가 <등록 상태>이고
    When 소비자가 장보기 목록을 조회하면
    Then D1의 상품은 목록에 <노출>

    Examples:
      | 등록 상태 | 노출   |
      | draft     | 없다   |
      | pending   | 없다   |
      | rejected  | 없다   |
      | approved  | 있다   |

  @TC-REG-007 @P0 @BR-002 @AC-07 @BE @E2E @todo
  Scenario: 승인 전 상품의 상세 주소로 직접 들어가도 보이지 않는다
    Given D1의 상태가 pending이고
    When 소비자가 D1 상품의 상세 주소로 직접 들어가면
    Then 응답 상태 코드는 404다

  # 메모: 승인 전 상품 이벤트를 거부할지(오류) 조용히 버릴지(202, 저장 0건)는 백엔드 API 명세 확인 필요
  @TC-REG-007 @P0 @AC-07 @BE @E2E @todo
  Scenario: 승인 전 상품에 대한 행동 이벤트는 저장하지 않는다
    Given D1의 상태가 pending이고
    When 소비자가 D1 상품의 상세 조회 이벤트를 보내면
    Then D1 상품으로 저장된 이벤트는 0건이다
