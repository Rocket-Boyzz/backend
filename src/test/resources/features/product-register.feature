Feature: 진열 요청과 운영자 승인
  기업은 최신 수정본의 최신 내용 검사가 pass일 때만 진열 요청할 수 있다.
  테스트 상품은 운영자가 승인하기 전까지 장보기에 보이지 않고 행동 이벤트도 받지 않는다.
  기업은 진열 중인 상품을 고칠 수 없고, 승인 없이 내릴 수 있다.
  근거: ADR-006, ADR-017, 데이터 스키마(productDraft·productRevision·productCheck·productReview·categoryPriceStat)

  Background:
    Given 기업 K 계정으로 로그인해 있고
    And 기업 K의 테스트 상품 등록 건 D1이 있다

  # 설계 기법: 기대값 재계산 (표본 5개의 100g당 가격 → 중앙값·25%·75% 분위수)
  # 메모: 요구사항 원문의 "평균가"는 100g(ml)당 중앙값, 참고 범위는 25%~75% 분위수로 결정(2026-11-09 확인).
  #       backend methodVersion v1-per100-median-iqr, ADR 2026-11-03-category-price-stats
  @TC-REG-001 @P0 @FR-007 @AC-03 @BE @DB @todo
  Scenario: 가격 참고 정보는 같은 세부 카테고리 기존 상품 가격으로 다시 계산한 값과 같다
    Given 세부 카테고리 C에 진열 중인 기존 상품의 100g당 가격이 1000원, 2000원, 3000원, 4000원, 5000원이고
    When 기업 K가 C의 가격 참고 정보를 조회하면
    Then 가격 참고 정보 상태는 ok이고
    And 산출 상품 수는 5개다
    And 100g당 중앙값은 3000원이다
    And 참고 범위는 100g당 2000원부터 4000원까지다
    And 응답에 계산 시각이 있다

  # 설계 기법: 경계값 (표본 5개 이상이면 ok)
  # 메모: 표본 기준 5개는 backend 구현값(MIN_SAMPLE_COUNT). 이 값으로 유지(2026-11-09 확인), 요구사항 문서 반영 전
  @TC-REG-002 @P0 @FR-007 @BE @todo
  Scenario Outline: 기존 상품이 5개 미만이면 가격을 만들지 않고 산출 불가로 알린다
    Given 세부 카테고리 C에 진열 중인 기존 상품이 <상품 수>개이고
    When 기업 K가 C의 가격 참고 정보를 조회하면
    Then 가격 참고 정보 상태는 <상태>이고
    And 산출 상품 수는 <상품 수>개다
    And 100g당 중앙값과 참고 범위는 <가격 값>

    Examples:
      | 상품 수 | 상태         | 가격 값     |
      | 0       | insufficient | 비어 있다   |
      | 4       | insufficient | 비어 있다   |
      | 5       | ok           | 채워져 있다 |

  # 설계 기법: 동등 분할 (표본에 넣지 않는 상품)
  @TC-REG-002 @P0 @FR-007 @BE @todo
  Scenario Outline: 테스트 상품과 내린 상품은 가격 참고 표본에 넣지 않는다
    Given 세부 카테고리 C에 진열 중인 기존 상품이 5개이고
    And C에 <표본 밖 상품>이 1개 더 있다
    When 기업 K가 C의 가격 참고 정보를 조회하면
    Then 산출 상품 수는 5개다

    Examples:
      | 표본 밖 상품            |
      | 진열 중인 테스트 상품   |
      | 내린 기존 상품          |

  @TC-REG-016 @P0 @BR-015 @AC-03 @BE @todo
  Scenario: 가격 참고 정보를 조회해도 저장된 테스트 가격은 바뀌지 않는다
    Given D1의 최신 수정본 테스트 가격이 1500원이고
    And D1 카테고리의 100g당 중앙값이 3000원이다
    When 기업 K가 D1 카테고리의 가격 참고 정보를 조회하면
    Then D1의 최신 수정본 테스트 가격은 1500원이다

  # 설계 기법: 동등 분할 (필수 항목마다 하나씩 비움)
  # 메모: 원문 5개(상품명·카테고리·테스트 가격·용량/구성·상품 설명)에 전체 중량·핵심 특징을 더해 7개로 본다
  #       (2026-11-09 확인. 화면·서버 구현과 같음, backend ProductInputRules·ROC-172·180). 대표 이미지는 TC-REG-019
  @TC-REG-003 @P0 @FR-014 @AC-06 @BE @todo
  Scenario Outline: 필수 항목이 빠진 상품 정보는 저장하지 않고 빠진 항목을 알려 준다
    Given D1에 저장할 상품 정보에서 <빠진 항목>이 비어 있고
    When 기업 K가 D1의 상품 정보를 저장하면
    Then 상품 정보 저장은 거부되고
    And 오류 코드는 REQUIRED_FIELD_MISSING이다
    And 응답의 빠진 항목에 <빠진 항목>이 있다

    Examples:
      | 빠진 항목   |
      | 상품명      |
      | 카테고리    |
      | 테스트 가격 |
      | 용량/구성   |
      | 전체 중량   |
      | 핵심 특징   |
      | 상품 설명   |

  @TC-REG-003 @P0 @FR-014 @AC-06 @BE @todo
  Scenario: 저장한 상품 정보가 없는 등록 건은 진열 요청할 수 없다
    Given D1에 저장한 상품 정보가 없고
    When 기업 K가 D1의 진열을 요청하면
    Then 진열 요청은 거부됨이다

  # 설계 기법: 동등 분할 (허용 형식 / 허용하지 않는 형식). 형식은 확장자가 아니라 파일 내용으로 판별한다(backend ImageFormat)
  @TC-REG-018 @P1 @FR-015 @BE @todo
  Scenario Outline: 허용한 형식의 이미지는 저장한다
    When 기업 K가 <형식> 이미지를 올리면
    Then 이미지는 저장된다

    Examples:
      | 형식 |
      | jpeg |
      | png  |
      | webp |

  @TC-REG-018 @P1 @FR-015 @BE @todo
  Scenario Outline: 허용하지 않는 형식의 파일은 저장하지 않는다
    When 기업 K가 <파일>을 올리면
    Then 이미지는 UNSUPPORTED_IMAGE_TYPE으로 거부된다

    Examples:
      | 파일                         |
      | gif 이미지                   |
      | 확장자만 .png인 텍스트 파일 |

  # 설계 기법: 경계값 (최대 크기)
  # 메모: 5MB는 backend 기본값(rocket.product-image.max-bytes). 이 값으로 유지(2026-11-09 확인), 요구사항 문서 반영 전(S-17)
  @TC-REG-018 @P1 @FR-015 @BE @todo
  Scenario Outline: 최대 크기를 넘는 이미지는 저장하지 않는다
    When 기업 K가 <크기> png 이미지를 올리면
    Then 이미지는 <결과>

    Examples:
      | 크기          | 결과                       |
      | 5242880바이트 | 저장된다                   |
      | 5242881바이트 | IMAGE_TOO_LARGE로 거부된다 |

  # 설계 기법: 결정 테이블 (필수값 O · 대표 이미지 X → 진열 요청 불가)
  @TC-REG-019 @P0 @FR-015 @BR-017 @AC-06 @AIR-002 @BE @todo
  Scenario: 대표 이미지가 없으면 상품 정보를 저장하지 않고 빠진 항목으로 알려 준다
    Given D1에 저장할 상품 정보에서 대표 이미지가 비어 있고
    When 기업 K가 D1의 상품 정보를 저장하면
    Then 상품 정보 저장은 거부되고
    And 오류 코드는 REQUIRED_FIELD_MISSING이다
    And 응답의 빠진 항목에 대표 이미지가 있다

  # 메모: 다른 기업이 올린 이미지를 대표 이미지로 저장하는 경우. backend는 저장 때 400 INVALID_INPUT, 진열 요청 때 REQUIRED_FIELD_MISSING으로 막는다
  @TC-REG-019 @P0 @BR-017 @BE @todo
  Scenario: 다른 기업이 올린 이미지는 대표 이미지로 저장할 수 없다
    Given 기업 M이 올린 이미지 I2가 있고
    And D1에 저장할 상품 정보의 대표 이미지가 I2이다
    When 기업 K가 D1의 상품 정보를 저장하면
    Then 상품 정보 저장은 거부되고
    And 오류 코드는 INVALID_INPUT이다

  # 설계 기법: 결정 테이블 (최신 수정본의 최신 검사 결과)
  # 메모: 금지어(브랜드명·상표) 목록과 관리 위치는 미정(S-10). 예시는 요구사항 문서의 금지어를 쓴다
  @TC-REG-006 @P0 @FR-017 @AIR-004 @BE
  Scenario Outline: 최신 수정본의 최신 검사를 통과해야 진열 요청할 수 있다
    Given D1의 최신 수정본에 대한 최신 내용 검사 결과가 <검사 결과>이고
    When 기업 K가 D1의 진열을 요청하면
    Then 진열 요청은 <요청 결과>다

    Examples:
      | 검사 결과 | 요청 결과 |
      | pass      | 접수됨    |
      | fail      | 거부됨    |

  @TC-REG-006 @P0 @FR-017 @AIR-004 @BE
  Scenario: 이전 수정본이 검사를 통과했어도 최신 수정본이 통과하지 못하면 진열 요청할 수 없다
    Given D1의 첫 번째 수정본은 내용 검사를 통과했고
    And D1의 두 번째 수정본 소개문에 "신라면보다 맛있는"이 들어가 내용 검사에 실패했고
    When 기업 K가 D1의 진열을 요청하면
    Then 진열 요청은 거부됨이다

  # 설계 기법: 상태 전이 (draft → pending → approved / rejected)
  @TC-REG-007 @P0 @FR-017 @BR-002 @AC-07 @BE @FE @E2E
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

  @TC-REG-007 @P0 @BR-002 @AC-07 @BE @API
  Scenario: 승인 전 상품의 상세 주소로 직접 들어가도 보이지 않는다
    Given D1의 상태가 pending이고
    When 소비자가 D1 상품의 상세 주소로 직접 들어가면
    Then 응답 상태 코드는 404다

  # 메모: 승인 전 상품은 product 행이 없어 이벤트를 400 INVALID_EVENT로 거부한다(backend ROC-115, ADR-026)
  @TC-REG-007 @P0 @AC-07 @BE @API
  Scenario: 승인 전 상품에 대한 행동 이벤트는 저장하지 않는다
    Given D1의 상태가 pending이고
    When 소비자가 D1 상품의 상세 조회 이벤트를 보내면
    Then D1 상품으로 저장된 이벤트는 0건이다

  # 메모: 금지어(브랜드명·상표) 목록과 관리 위치는 미정(S-10). 예시는 요구사항 문서의 금지어를 쓴다
  @TC-REG-005 @P0 @AIR-004 @AC-06 @BE @todo
  Scenario: 진열 요청이 금지어 검사에 걸리면 걸린 표현을 알려 준다
    Given D1의 최신 수정본 소개문에 "신라면보다 맛있는"이 들어가 있고
    When 기업 K가 D1의 진열을 요청하면
    Then 진열 요청은 거부됨이다
    And 오류 코드는 CONTENT_CHECK_FAILED이다
    And 응답의 걸린 표현에 "신라면"이 있다

  # 설계 기법: 상태 전이 (검사 fail → 수정본 저장 → 재검사 pass → pending)
  @TC-REG-005 @P0 @AIR-004 @AC-06 @BE @todo
  Scenario: 걸린 표현을 뺀 수정본을 저장하면 다시 검사해 진열 요청이 접수된다
    Given D1의 첫 번째 수정본 소개문에 "신라면보다 맛있는"이 들어가 내용 검사에 실패했고
    And 기업 K가 그 표현을 뺀 두 번째 수정본을 저장했고
    When 기업 K가 D1의 진열을 요청하면
    Then 진열 요청은 접수됨이다
    And D1의 상태는 pending이다

  @TC-REG-008 @P0 @FR-018 @BE @todo
  Scenario: 운영자가 승인하면 심사받은 수정본 내용 그대로 진열 상품이 만들어진다
    Given D1의 상태가 pending이고
    And D1의 심사 대상 수정본 상품명은 "구운 김 스낵", 테스트 가격은 1500원이다
    When 운영자가 D1의 진열 요청을 승인하면
    Then D1의 상태는 approved이고
    And D1 상품은 진열 중이며 상품명은 "구운 김 스낵", 가격은 1500원이다

  # 메모: 승인 전 이벤트 거부는 TC-REG-007. 진열된 뒤에는 받아야 수집이 시작된 것이다
  @TC-REG-008 @P0 @FR-018 @BE @todo
  Scenario: 진열된 테스트 상품의 행동 이벤트는 저장한다
    Given D1의 상태가 approved이고
    When 소비자가 D1 상품의 상세 조회 이벤트를 보내면
    Then 그 이벤트가 D1 상품으로 1건 저장된다

  # 메모: 브랜드명은 기업 이름과 실제 상표를 뜻한다. 상품명·소개문 속 실제 상표는 금지어 검사(TC-REG-005·006)가 막는다
  @TC-REG-008 @P0 @BR-003 @BE @todo
  Scenario: 진열된 테스트 상품의 장보기 응답에는 기업 이름이 없다
    Given D1의 상태가 approved이고
    When 소비자가 D1 상품의 상세를 조회하면
    Then 응답에 기업 K의 이름이 없다

  # 설계 기법: 경계값 (반려 사유 1-500자, 앞뒤 공백을 지운 길이)
  # 메모: 500자는 backend 구현값(ADR 2026-11-02 product-review-reject-resubmit). 이 값으로 유지(2026-11-09 확인). 글자 수는 코드 포인트로 센다
  @TC-REG-009 @P1 @QA-01 @BE @todo
  Scenario Outline: 반려 사유가 비었거나 너무 길면 반려할 수 없다
    Given D1의 상태가 pending이고
    When 운영자가 사유 <사유>로 D1의 진열 요청을 반려하면
    Then 반려는 거부되고
    And 오류 코드는 <오류 코드>이다
    And D1의 상태는 pending이다

    Examples:
      | 사유      | 오류 코드       |
      | 빈 값     | REASON_REQUIRED |
      | 공백 3칸  | REASON_REQUIRED |
      | 501자     | INVALID_INPUT   |

  @TC-REG-009 @P1 @QA-01 @BE @DB @todo
  Scenario: 반려 사유는 앞뒤 공백을 지워 기업에게 그대로 전달된다
    Given D1의 상태가 pending이고
    When 운영자가 사유 "  상품명에 실제 상표가 들어 있어요  "로 D1의 진열 요청을 반려하면
    Then D1의 상태는 rejected이고
    And 기업 K가 조회한 D1의 반려 사유는 "상품명에 실제 상표가 들어 있어요"다

  @TC-REG-009 @P1 @QA-01 @BE @todo
  Scenario: 반려 사유가 500자면 반려된다
    Given D1의 상태가 pending이고
    When 운영자가 사유 500자로 D1의 진열 요청을 반려하면
    Then D1의 상태는 rejected이다

  # 설계 기법: 상태 전이 (rejected → 수정본 저장 → pending / 수정 없이 재요청 불가)
  @TC-REG-010 @P1 @QA-01 @BE @DB @todo
  Scenario Outline: 반려된 등록 건은 수정본을 새로 저장해야 다시 진열 요청할 수 있다
    Given D1이 반려되었고
    And 기업 K가 반려 뒤 D1의 수정본을 <수정 여부>
    When 기업 K가 D1의 진열을 요청하면
    Then 진열 요청은 <요청 결과>이다

    Examples:
      | 수정 여부           | 요청 결과 |
      | 새로 저장했다       | 접수됨    |
      | 저장하지 않았다     | 거부됨    |

  @TC-REG-011 @P1 @QA-02 @BE @todo
  Scenario: 승인 대기 중인 등록 건은 다시 진열 요청할 수 없다
    Given D1의 상태가 pending이고
    When 기업 K가 새 Idempotency-Key로 D1의 진열을 요청하면
    Then 진열 요청은 거부됨이다
    And 오류 코드는 REVIEW_ALREADY_PENDING이다

  @TC-REG-011 @P1 @QA-02 @BE @DB @todo
  Scenario: 같은 Idempotency-Key로 진열 요청을 두 번 보내도 심사 대기는 1건만 생긴다
    Given D1이 진열 요청할 수 있는 상태이고
    When 기업 K가 같은 Idempotency-Key로 D1의 진열을 두 번 요청하면
    Then 두 응답은 같은 심사 ID를 돌려주고
    And D1의 승인 대기 심사는 1건이다

  @TC-REG-012 @P1 @BR-018 @BE @DB @todo
  Scenario: 진열 중인 등록 건은 상품 정보를 고칠 수 없다
    Given D1의 상태가 approved이고
    When 기업 K가 D1의 상품 정보를 저장하면
    Then 상품 정보 저장은 거부되고
    And 오류 코드는 PRODUCT_LISTED이다
    And D1 상품의 상품명과 가격은 승인 때 그대로다

  @TC-REG-012 @P1 @BR-018 @BE @todo
  Scenario: 진열 중인 등록 건은 다시 진열 요청할 수 없다
    Given D1의 상태가 approved이고
    When 기업 K가 새 Idempotency-Key로 D1의 진열을 요청하면
    Then 진열 요청은 거부됨이다
    And 오류 코드는 PRODUCT_LISTED이다

  @TC-REG-013 @P0 @FR-048 @BE @todo
  Scenario: 기업은 운영자 승인 없이 자사 상품을 내릴 수 있다
    Given D1의 상태가 approved이고
    When 기업 K가 D1 상품을 내리면
    Then D1 상품의 상태는 hidden이다

  @TC-REG-013 @P0 @FR-048 @BE @todo
  Scenario: 다른 기업의 상품은 내릴 수 없다
    Given D1의 상태가 approved이고
    When 기업 M이 D1 상품을 내리면
    Then 상품 내리기는 거부되고
    And 오류 코드는 FORBIDDEN_COMPANY이다
    And D1 상품은 진열 중이다

  # 설계 기법: 동등 분할 (소비자가 상품을 찾는 경로 3가지)
  @TC-REG-013 @P0 @FR-048 @BE @todo
  Scenario Outline: 내린 상품은 장보기 목록·검색·상세에 나오지 않는다
    Given 기업 K가 진열 중이던 D1 상품을 내렸고
    When 소비자가 <조회>
    Then <결과>

    Examples:
      | 조회                                    | 결과                       |
      | 장보기 목록을 조회하면                  | D1 상품은 목록에 없다      |
      | D1 상품명으로 검색하면                  | D1 상품은 검색 결과에 없다 |
      | D1 상품의 상세를 조회하면               | 응답 상태 코드는 404다     |

  @TC-REG-014 @P0 @FR-048 @BE @API @todo
  Scenario: 내린 상품에 대한 새 행동 이벤트는 저장하지 않는다
    Given 기업 K가 진열 중이던 D1 상품을 내렸고
    When 소비자가 D1 상품의 상세 조회 이벤트를 보내면
    Then D1 상품으로 저장된 이벤트는 0건이다

  @TC-REG-014 @P0 @FR-048 @BE @DB @todo
  Scenario: 상품을 내려도 내리기 전 행동 이벤트는 남아 있다
    Given D1 상품에 내리기 전 상세 조회 이벤트가 3건 있고
    When 기업 K가 D1 상품을 내리면
    Then D1 상품의 내리기 전 이벤트 3건은 그대로 남아 있다
