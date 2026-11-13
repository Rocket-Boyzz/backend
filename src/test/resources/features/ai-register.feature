Feature: AI 상품 등록 도우미
  기업이 상품 등록을 시작할 때 AI가 돕는다. 1차 분석(한 줄 소개 → 카테고리·요소·외부 트렌드)과
  2차 설명 초안(기업 입력 → 소비자용 설명 초안과 브랜드·부적절 내용 검사), 대표 이미지 생성(상품 정보 → 카테고리 스타일 이미지 1장)으로 나뉜다.
  AI는 기업이 입력한 사실(가격·용량 등)을 바꾸지 않고, 검사에 걸린 초안을 다시 만들지 않는다.
  근거: ADR-013(202 + 작업 조회), ADR-014(금지어 초안 재생성 없음), ADR-017(입력 보호), ADR-072(대표 이미지 생성), AI 서버 API 명세서 §5,
  ai 저장소 ADR 2026-11-05 상품 설명 초안 생성(ROC-89), 2026-11-12 대표 이미지 생성(ROC-300)

  # ── 1차 분석 · 외부 트렌드 (ROC-88) ──
  # 메모: 아래 TC-AIREG-005는 ai PR #77(ROC-88 주별 지수) 병합 뒤에 썼다. 이미 구현된 동작이라 @todo를 지우면 처음부터 통과할 수 있다.

  # 설계 기법: 동등 분할 (빈 문자열 / 공백뿐)
  # 기준: 앞뒤 공백을 지운 뒤 비면 400 ONE_LINER_REQUIRED "한 줄 소개를 입력해 주세요."(backend IdeaAnalysisService, ai app/main.py 같은 코드·문구)
  # 메모: 한 줄 소개 칸이 아예 없을 때 backend는 ONE_LINER_REQUIRED, ai는 요청 형식 오류(INVALID_INPUT)로 달라 Examples에서 뺐다. ai도 같은 코드로 맞출지 확인 필요
  # 메모: RTM 계층은 FE;API지만 ai-register는 api-tests 파일이 없어 @API를 붙이지 않았다. backend와 ai가 모두 같은 검사를 해서 @BE @AI로 나눴다
  @TC-AIREG-001 @P1 @FR-005 @AC-01 @AIR-002 @BE @AI @todo
  Scenario Outline: 한 줄 소개가 비어 있으면 1차 분석을 시작하지 않고 보완을 요청한다
    Given 1차 분석 요청의 한 줄 소개가 <소개 상태>이고
    When 1차 분석을 요청하면
    Then 응답 상태 코드는 400이다
    And 오류 코드는 ONE_LINER_REQUIRED이다
    And 1차 분석 작업은 만들어지지 않는다

    Examples:
      | 소개 상태 |
      | 빈 문자열 |
      | 공백뿐    |

  # 메모: ai는 backend가 붙이는 서비스 세부 카테고리 목록도 함께 받는다. 기업이 넣는 값이 한 줄 소개뿐이라는 뜻이다
  @TC-AIREG-020 @P1 @FR-005 @AC-01 @BE @AI @todo
  Scenario: 원가·가격 없이 한 줄 소개만으로 1차 분석을 시작한다
    Given 1차 분석 요청에 한 줄 소개 "트러플 짜장라면"만 있고
    When 1차 분석을 요청하면
    Then 응답 상태 코드는 202이다
    And 작업 종류는 idea_analysis다

  # 설계 기법: 정상 흐름
  # 기준: backend 202 { jobId, type: "image_draft", status, statusUrl, attemptNo, remainingRetries }, 생성 그룹당 처음 1회 + 재시도 2회(ai ADR 결정 3)
  @TC-AIREG-021 @P2 @FR-020 @BE @todo
  Scenario: 새 생성 그룹의 첫 대표 이미지 생성 요청은 첫 시도로 접수하고 재시도 2회가 남는다
    Given 기업 K 계정으로 로그인해 있고
    And 생성 그룹 G1에 생성 시도가 없고
    When 기업 K가 G1으로 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다
    And 작업 종류는 image_draft다
    And 응답의 상태 조회 주소는 /api/v1/ai-jobs/{jobId}이다
    And 응답의 시도 번호는 1이고 남은 재시도는 2회다

  # 설계 기법: 상태 변화 (AI COMPLETED → 저장 → 결과 변환)
  # 기준: backend가 AI COMPLETED를 처음 받으면 이미지를 저장소에 올리고 productImage(imageType generated, companyId = 요청 기업)를 만든다.
  #   결과는 { image: { id, url, mimeType }, style, attemptNo, remainingRetries }이고(check 없음, 검사 제거 ADR 영향) base64는 브라우저에 보내지 않는다(ai ADR 결정 1-3, 4)
  @TC-AIREG-021 @P2 @FR-020 @BE @todo
  Scenario: 생성이 끝나면 이미지를 기업 K의 생성 이미지로 저장하고 결과에는 이미지 주소만 준다
    Given 기업 K가 생성 그룹 G1으로 요청한 대표 이미지 생성 작업 J1을 AI 서버가 끝냈고
    When 기업 K가 J1을 조회하면
    Then 작업 상태는 COMPLETED다
    And 작업 결과에 이미지 ID·주소와 형식 image/webp가 있고 base64는 없다
    And 결과 이미지는 imageType generated, 기업 K 소유로 저장돼 있다
    And G1의 생성 기록 상태는 completed다

  # 설계 기법: 동등 분할 (빈 필수값 / uuid 아닌 그룹 ID / 키워드 개수 초과)
  # 기준: 입력 400은 설명 초안과 같은 규칙·코드(REQUIRED_FIELD_MISSING, INVALID_INPUT, TOO_MANY_KEYWORDS).
  #   generationGroupId가 uuid가 아니면 400 INVALID_INPUT(ai ADR 결정 3 검사 순서 1). TOO_MANY_KEYWORDS는 backend ErrorCode에 이미 있다
  @TC-AIREG-021 @P2 @FR-020 @BE @todo
  Scenario Outline: 입력이 규칙에 맞지 않으면 대표 이미지 생성을 접수하지 않는다
    Given 기업 K 계정으로 로그인해 있고
    And 대표 이미지 생성 요청에서 <입력>
    When 기업 K가 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 400이다
    And 오류 코드는 <오류 코드>다

    Examples:
      | 입력                         | 오류 코드              |
      | 생성 그룹 ID가 비어 있고     | REQUIRED_FIELD_MISSING |
      | 상품명이 비어 있고           | REQUIRED_FIELD_MISSING |
      | 카테고리가 비어 있고         | REQUIRED_FIELD_MISSING |
      | 특징이 비어 있고             | REQUIRED_FIELD_MISSING |
      | 생성 그룹 ID가 uuid가 아니고 | INVALID_INPUT          |
      | 키워드가 11개이고            | TOO_MANY_KEYWORDS      |

  # 설계 기법: 경계값 (키워드 최대 10개)
  @TC-AIREG-021 @P2 @FR-020 @BE @todo
  Scenario: 키워드가 10개인 대표 이미지 생성 요청은 접수한다
    Given 기업 K 계정으로 로그인해 있고
    And 대표 이미지 생성 요청에서 키워드가 10개이고
    When 기업 K가 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다

  # 기준: backend는 categoryId로 세부 카테고리 이름(categoryName)과 중분류 네이버 코드(midCategoryCode)를 붙여 넘기고, AI 서버는 이미지 입력을 받지 않는다(ai ADR 결정 1-2, 2)
  # 메모: 생성 요청 본문에는 이미지 칸이 없다. 같은 기업에 올린 이미지가 있어도 AI 요청이 상품 정보뿐인지 본다
  @TC-AIREG-022 @P2 @FR-020 @BE @todo
  Scenario: 사진을 올린 상태에서 AI로 만들어도 AI 서버에는 상품 정보만 보낸다
    Given 기업 K가 올린 이미지 I1이 있고
    And 세부 카테고리 C의 이름이 "봉지라면"이고 중분류 네이버 코드가 50013960이고
    When 기업 K가 카테고리 C로 대표 이미지 생성을 요청하면
    Then AI 서버에 보낸 대표 이미지 생성 요청의 칸은 name·categoryName·midCategoryCode·keyFeatures·keywords뿐이다
    And AI 서버에 보낸 categoryName은 "봉지라면"이고 midCategoryCode는 50013960이다

  # 설계 기법: 상태 변화 (올린 사진 → 생성 이미지로 교체)
  # 기준: 적용은 결과의 image.id를 수정본 저장의 mainProductImageId에 넣는 것이다. 새 "적용" API는 없다(ai ADR 결정 1-4)
  @TC-AIREG-022 @P2 @FR-020 @BR-017 @BE @todo
  Scenario: 올린 사진 대신 기업 K의 생성 이미지를 대표 이미지로 저장할 수 있다
    Given 기업 K의 등록 건 D1 최신 수정본의 대표 이미지가 기업 K가 올린 이미지 I1이고
    And 기업 K가 대표 이미지 생성으로 받은 이미지 N1이 있고
    When 기업 K가 대표 이미지를 N1로 바꿔 D1의 상품 정보를 저장하면
    Then 상품 정보는 저장되고
    And D1 최신 수정본의 대표 이미지는 N1이다

  # 기준: 생성 이미지의 companyId는 요청 기업이라 기존 소유 검사를 그대로 거친다(ai ADR 결정 1-4). 다른 기업 이미지는 저장 때 400 INVALID_INPUT(TC-REG-019 메모)
  @TC-AIREG-022 @P2 @FR-020 @BR-017 @BE @todo
  Scenario: 다른 기업이 만든 생성 이미지는 대표 이미지로 저장할 수 없다
    Given 기업 K의 등록 건 D1이 있고
    And 기업 M이 대표 이미지 생성으로 받은 이미지 N2가 있고
    When 기업 K가 대표 이미지를 N2로 해 D1의 상품 정보를 저장하면
    Then 상품 정보 저장은 거부되고
    And 오류 코드는 INVALID_INPUT이다

  # 설계 기법: 예외 흐름 (저장소 업로드 실패)
  # 기준: 저장에 실패하면 작업을 FAILED(UPLOAD_FAILED)로 보이고 실패한 시도이므로 횟수에 넣지 않는다(ai ADR 결정 1-3)
  @TC-AIREG-025 @P2 @FR-020 @BE @todo
  Scenario: 생성 이미지를 저장소에 올리지 못하면 작업을 UPLOAD_FAILED로 실패시킨다
    Given 기업 K가 생성 그룹 G1으로 요청한 대표 이미지 생성 작업 J1을 AI 서버가 끝냈고
    And 저장소 업로드가 실패하고
    When 기업 K가 J1을 조회하면
    Then 작업 상태는 FAILED다
    And 작업 오류 코드는 UPLOAD_FAILED다
    And G1의 생성 기록 상태는 failed다

  # 설계 기법: 동등 분할 (실패 원인) + 상태 변화 (requested → failed, 횟수 돌려줌)
  # 기준: 그룹 횟수는 failed가 아닌 시도만 세고, 입력 비교는 마지막 완료 시도와만 한다(실패한 시도와 같은 입력으로 다시 시도 가능)(ai ADR 결정 3)
  # 메모: AI 작업이 FAILED(IMAGE_GENERATION_FAILED·RESULT_EXPIRED)로 끝났을 때 backend가 생성 기록을 failed로 바꾼다는 문장은 ADR에 따로 없다.
  #   "생성 실패는 기업 잘못이 아니므로 횟수를 돌려준다"에서 읽었다. 확인 필요
  # 메모: 실패 뒤 다시 요청한 응답의 시도 번호(attemptNo)가 실패한 시도를 세는지 ADR에 없어 남은 재시도만 본다
  @TC-AIREG-025 @P2 @FR-020 @BE @todo
  Scenario Outline: 생성이 실패한 시도는 횟수에 넣지 않아 같은 입력으로 다시 요청할 수 있다
    Given 기업 K가 생성 그룹 G1에서 처음 요청한 대표 이미지 생성이 <실패 원인>으로 실패했고
    When 기업 K가 G1으로 같은 입력의 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다
    And 응답의 남은 재시도는 2회다

    Examples:
      | 실패 원인                            |
      | AI 작업 오류 IMAGE_GENERATION_FAILED |
      | AI 작업 오류 RESULT_EXPIRED          |
      | 저장소 업로드 실패 UPLOAD_FAILED     |

  # 설계 기법: 경계값 (requested 10분, 9분 59초는 TC-AIREG-033) + 상태 변화 (requested → failed)
  # 기준: requested로 10분이 지난 기록은 실패로 본다. 횟수에 넣지 않고, 진행 중 검사에서 빼고, 처리할 때 failed로 바꾼다(ai ADR 결정 3 끝나지 않은 시도)
  # 메모: 정확히 10분일 때 어느 쪽인지 ADR에 없어 10분 1초를 썼다
  @TC-AIREG-028 @P2 @FR-020 @BE @todo
  Scenario: 요청 상태로 10분이 지난 시도는 진행 중으로 보지 않고 횟수에도 넣지 않는다
    Given 기업 K가 생성 그룹 G1에서 처음 요청한 대표 이미지 생성 기록 A1이 requested로 10분 1초 지났고
    When 기업 K가 G1으로 같은 입력의 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다
    And 응답의 남은 재시도는 2회다
    And 생성 기록 A1의 상태는 failed다

  # 설계 기법: 상태 변화 (requested 10분 지남 → 늦게 완료 확인 → completed)
  # 기준: 10분이 지난 뒤 조회로 COMPLETED가 확인되면 정상대로 저장하고 completed로 바꾼다(ai ADR 결정 3 끝나지 않은 시도)
  @TC-AIREG-028 @P2 @FR-020 @BE @todo
  Scenario: 10분이 지난 뒤에 완료가 확인된 시도는 정상대로 저장한다
    Given 기업 K가 생성 그룹 G1에서 요청한 대표 이미지 생성 기록 A1이 requested로 10분 1초 지났고
    And A1의 AI 작업 J1은 COMPLETED로 끝나 있고
    When 기업 K가 J1을 조회하면
    Then 작업 상태는 COMPLETED다
    And 결과 이미지는 imageType generated, 기업 K 소유로 저장돼 있다
    And 생성 기록 A1의 상태는 completed다

  # 설계 기법: 경계값 (생성 그룹당 최대 3회 = 처음 1회 + 재시도 2회)
  # 기준: 그룹당 최대 3회, failed가 아닌 시도만 센다(ai ADR 결정 3)
  @TC-AIREG-030 @P2 @FR-020 @BE @todo
  Scenario Outline: 생성 그룹마다 처음 1회와 재시도 2회까지 대표 이미지를 만든다
    Given 기업 K의 생성 그룹 G1에 완료된 생성 시도가 <완료 시도>번 있고
    When 기업 K가 G1으로 입력을 바꿔 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다
    And 응답의 시도 번호는 <시도 번호>이고 남은 재시도는 <남은 재시도>회다

    Examples:
      | 완료 시도 | 시도 번호 | 남은 재시도 |
      | 1         | 2         | 1           |
      | 2         | 3         | 0           |

  # 기준: 그룹 3회 소진은 409 IMAGE_GENERATION_LIMIT, details { maxAttempts: 3 }(ai ADR 결정 3 검사 순서 2)
  @TC-AIREG-030 @P2 @FR-020 @BE @todo
  Scenario: 생성 그룹의 3회를 모두 쓰면 입력을 바꿔도 대표 이미지를 만들지 않는다
    Given 기업 K의 생성 그룹 G1에 완료된 생성 시도가 3번 있고
    When 기업 K가 G1으로 입력을 바꿔 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 409이다
    And 오류 코드는 IMAGE_GENERATION_LIMIT이다
    And 오류 상세의 최대 시도 수는 3이다

  # 설계 기법: 결정 표 (검사 순서: 그룹 소진이 입력 그대로보다 먼저, 앞에서 걸린 하나만 응답)
  @TC-AIREG-030 @P2 @FR-020 @BE @todo
  Scenario: 3회를 모두 쓴 그룹에 마지막 완료 시도와 같은 입력으로 요청하면 횟수 소진으로 알린다
    Given 기업 K의 생성 그룹 G1에 완료된 생성 시도가 3번 있고
    When 기업 K가 G1으로 마지막 완료 시도와 같은 입력의 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 409이다
    And 오류 코드는 IMAGE_GENERATION_LIMIT이다

  # 설계 기법: 동등 분할 (같은 그룹 / 새 그룹)
  # 기준: 횟수는 생성 그룹마다 센다. 새 그룹으로 우회하는 것은 기업 하루 상한(TC-AIREG-032)이 막는다(ai ADR 결정 3)
  @TC-AIREG-030 @P2 @FR-020 @BE @todo
  Scenario: 3회를 모두 쓴 그룹과 다른 새 생성 그룹은 처음부터 센다
    Given 기업 K의 생성 그룹 G1에 완료된 생성 시도가 3번 있고
    When 기업 K가 새 생성 그룹 G2로 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다
    And 응답의 시도 번호는 1이고 남은 재시도는 2회다

  # 설계 기법: 동등 분할 (정규화하면 같은 입력)
  # 기준: 입력 지문 = name·keyFeatures(앞뒤 공백 제거, 안쪽 연속 공백은 하나로)·categoryId·keywords(공백 제거·빈 값 제거 후 정렬)를 정규화한 JSON의 SHA-256.
  #   그룹의 마지막 완료 시도와 같으면 409 IMAGE_INPUT_UNCHANGED(ai ADR 결정 3 검사 순서 3)
  # 메모: 키워드의 "공백 제거"가 앞뒤 공백만인지 안쪽 공백까지인지 ADR 문장으로 알 수 없어 키워드는 순서·빈 값만 바꿨다. 확인 필요
  @TC-AIREG-031 @P2 @FR-020 @BE @todo
  Scenario Outline: 마지막 완료 시도와 정규화한 입력이 같으면 다시 만들지 않는다
    Given 기업 K의 생성 그룹 G1의 마지막 완료 시도 입력이 상품명 "트러플 짜장라면", 카테고리 C, 특징 "검은 트러플 소스", 키워드 "트러플"·"짜장"이고
    When 기업 K가 G1으로 <이번 입력>으로 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 409이다
    And 오류 코드는 IMAGE_INPUT_UNCHANGED다

    Examples:
      | 이번 입력                                  |
      | 같은 입력                                  |
      | 상품명 " 트러플 짜장라면 "(앞뒤 공백)      |
      | 특징 "검은  트러플   소스"(안쪽 연속 공백) |
      | 키워드 "짜장"·"트러플"(순서만 바꿈)        |
      | 키워드 "트러플"·""·"짜장"(빈 값 더함)      |

  # 설계 기법: 동등 분할 (지문에 들어가는 칸 하나씩 바꿈)
  @TC-AIREG-031 @P2 @FR-020 @BE @todo
  Scenario Outline: 상품명·카테고리·특징·키워드 중 하나라도 바뀌면 다시 만들 수 있다
    Given 기업 K의 생성 그룹 G1의 마지막 완료 시도 입력이 상품명 "트러플 짜장라면", 카테고리 C, 특징 "검은 트러플 소스", 키워드 "트러플"·"짜장"이고
    When 기업 K가 G1으로 <이번 입력>으로 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다

    Examples:
      | 이번 입력                               |
      | 상품명만 "트러플 짜장면"으로 바꾼 입력  |
      | 카테고리만 D로 바꾼 입력                |
      | 특징만 "매콤한 트러플 소스"로 바꾼 입력 |
      | 키워드 "라면"을 더한 입력               |

  # 설계 기법: 상태 변화 (완료 A → 실패 B → 다시 A)
  # 기준: 마지막 "완료된" 시도와 비교하고 실패한 시도와는 비교하지 않는다(ai ADR 결정 3)
  @TC-AIREG-031 @P2 @FR-020 @BE @todo
  Scenario: 마지막 완료 시도 뒤에 다른 입력의 시도가 실패했어도 마지막 완료 시도와 비교한다
    Given 기업 K의 생성 그룹 G1에서 입력 A로 한 시도가 완료됐고
    And 그 뒤 G1에서 입력 B로 한 시도가 실패했고
    When 기업 K가 G1으로 입력 A의 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 409이다
    And 오류 코드는 IMAGE_INPUT_UNCHANGED다

  # 설계 기법: 경계값 (기업 하루 20회) + 동등 분할 (한국 시간 오늘 / 어제)
  # 기준: 기업 하루 상한 20회(설정 rocket.image-generation.daily-limit-per-company, 한국 시간 기준 하루),
  #   넘으면 429 IMAGE_GENERATION_DAILY_LIMIT, details { limit: 20 }(ai ADR 결정 3 검사 순서 4)
  # 메모: 20회는 비용 기준 잠정값이다(ADR 확인 필요). 바뀌면 값을 고친다
  # 메모: 하루 상한에 실패한 시도도 넣는지 ADR에 없다(그룹 횟수는 failed를 뺀다). 여기서는 완료된 시도만 썼다. 확인 필요
  @TC-AIREG-032 @P2 @FR-020 @BE @todo
  Scenario: 오늘 완료한 생성 시도가 19번이면 새 생성 그룹으로 대표 이미지를 만들 수 있다
    Given 기업 K가 한국 시간 오늘 여러 생성 그룹에서 완료한 생성 시도가 19번이고
    When 기업 K가 새 생성 그룹 G9로 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다

  @TC-AIREG-032 @P2 @FR-020 @BE @todo
  Scenario: 오늘 완료한 생성 시도가 20번이면 새 생성 그룹이어도 대표 이미지를 만들지 않는다
    Given 기업 K가 한국 시간 오늘 여러 생성 그룹에서 완료한 생성 시도가 20번이고
    When 기업 K가 새 생성 그룹 G9로 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 429이다
    And 오류 코드는 IMAGE_GENERATION_DAILY_LIMIT이다
    And 오류 상세의 하루 상한은 20이다

  # 기준: 두 시각은 UTC로는 같은 날(2026-11-11)이다. UTC로 하루를 세면 429가 나와 이 시나리오가 실패한다
  @TC-AIREG-032 @P2 @FR-020 @BE @todo
  Scenario: 한국 시간 어제 완료한 생성 시도는 오늘 하루 상한에 넣지 않는다
    Given 기업 K가 2026-11-11 23:59(한국 시간)까지 완료한 생성 시도가 20번이고
    And 지금이 2026-11-12 00:01(한국 시간)이고
    When 기업 K가 새 생성 그룹 G9로 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다

  # 설계 기법: 경계값 (진행 중 = requested 10분 안, 10분 1초는 TC-AIREG-028) + 동등 분할 (같은 그룹 / 다른 그룹)
  # 기준: 같은 그룹에 진행 중(10분 안의 requested) 시도가 있으면 409 IMAGE_GENERATION_IN_PROGRESS. 두 번 눌러 횟수를 두 번 쓰는 것을 막는다(ai ADR 결정 3 검사 순서 5)
  @TC-AIREG-033 @P2 @FR-020 @BE @todo
  Scenario Outline: 같은 생성 그룹에 생성 중인 시도가 있으면 새 요청을 받지 않는다
    Given 기업 K가 생성 그룹 G1에서 요청한 대표 이미지 생성 기록이 requested로 <지난 시간> 지났고
    When 기업 K가 G1으로 같은 입력의 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 409이다
    And 오류 코드는 IMAGE_GENERATION_IN_PROGRESS다
    And AI 서버에 새 대표 이미지 생성 요청을 보내지 않는다

    Examples:
      | 지난 시간 |
      | 1초       |
      | 9분 59초  |

  @TC-AIREG-033 @P2 @FR-020 @BE @todo
  Scenario: 다른 생성 그룹에서 생성 중인 시도는 새 그룹 요청을 막지 않는다
    Given 기업 K가 생성 그룹 G1에서 요청한 대표 이미지 생성 기록이 requested로 1초 지났고
    When 기업 K가 새 생성 그룹 G2로 대표 이미지 생성을 요청하면
    Then 응답 상태 코드는 202이다

  # 설계 기법: 결정 표 (이미지 종류 × 만든 지 24시간 × 가리키는 곳)
  # 기준: 1시간마다 도는 정리 작업이 imageType generated, 만든 지 24시간 지남, 어떤 productRevision·product의 mainProductImageId도 가리키지 않음을
  #   모두 만족하는 이미지를 저장소와 행에서 지운다. 한 번이라도 수정본에 쓰인 이미지와 업로드 이미지는 지우지 않는다(ai ADR 결정 5)
  # 메모: 정확히 24시간인 경우는 ADR에 없어 23시간 59분·24시간 1분만 썼다
  @TC-AIREG-034 @P2 @FR-020 @BE @todo
  Scenario Outline: 정리 작업은 24시간 넘게 아무 곳에도 쓰이지 않은 생성 이미지만 지운다
    Given 기업 K의 <종류> 이미지 X1이 만든 지 <지난 시간> 지났고
    And X1을 가리키는 곳은 <가리키는 곳>
    When 이미지 정리 작업이 돌면
    Then X1은 <결과>

    Examples:
      | 종류   | 지난 시간   | 가리키는 곳                    | 결과                            |
      | 생성   | 24시간 1분  | 없다                           | 저장소와 이미지 행에서 지워진다 |
      | 생성   | 23시간 59분 | 없다                           | 남아 있다                       |
      | 생성   | 24시간 1분  | 최신이 아닌 이전 수정본 하나다 | 남아 있다                       |
      | 생성   | 24시간 1분  | 진열 중인 상품이다             | 남아 있다                       |
      | 업로드 | 24시간 1분  | 없다                           | 남아 있다                       |

  # 설계 기법: 예외 흐름 (저장소 삭제 실패 → 다음 실행 때 다시 시도)
  # 기준: 저장소 삭제가 실패하면 행을 남기고 다음 실행 때 다시 시도한다(ERROR 로그)(ai ADR 결정 5)
  @TC-AIREG-034 @P2 @FR-020 @BE @todo
  Scenario: 저장소에서 지우지 못한 생성 이미지는 행을 남긴다
    Given 기업 K의 생성 이미지 N1이 만든 지 24시간 1분 지났고 가리키는 곳이 없고
    And 저장소 삭제가 실패하고
    When 이미지 정리 작업이 돌면
    Then N1의 이미지 행은 남아 있고
    And ERROR 로그가 남는다

  @TC-AIREG-034 @P2 @FR-020 @BE @todo
  Scenario: 지난 정리 때 지우지 못한 생성 이미지는 다음 정리 때 지운다
    Given 기업 K의 생성 이미지 N1이 지난 정리 때 저장소 삭제에 실패해 행이 남아 있고
    When 이미지 정리 작업이 다시 돌면
    Then N1은 저장소와 이미지 행에서 지워진다

  # 설계 기법: 상태 변화 (첫 결과 → 다시 만들기 → 첫 결과로 돌아감)
  # 기준: 새로 생성할 때 이전 생성 이미지를 바로 지우지 않는다. 기업이 앞 결과로 돌아갈 수 있게 24시간 둔다(ai ADR 결정 5)
  @TC-AIREG-034 @P2 @FR-020 @BE @todo
  Scenario: 다시 만든 뒤에도 앞 생성 이미지를 대표 이미지로 저장할 수 있다
    Given 기업 K의 등록 건 D1이 있고
    And 기업 K가 생성 그룹 G1의 첫 시도로 생성 이미지 N1을, 두 번째 시도로 N2를 받았고
    When 기업 K가 대표 이미지를 N1로 해 D1의 상품 정보를 저장하면
    Then 상품 정보는 저장되고
    And D1 최신 수정본의 대표 이미지는 N1이다

  # 설계 기법: 정상 흐름 (지금 업로드 흐름 그대로)
  # 기준: 기업이 올린 사진(imageType upload)은 AI가 처리·검사하지 않고 업로드 → 수정본 저장 → 진열 요청 → 운영자 심사로 간다(ADR-072 결정 1, ai ADR 결정 1-5)
  # 메모: 운영자 심사 상세에 이미지 출처(업로드·생성)를 보일지는 ADR "확인 필요"에 남아 있다. 정해지면 운영자 화면 시나리오를 더한다
  @TC-AIREG-035 @P1 @FR-020 @BR-017 @BE @todo
  Scenario: 올린 사진을 대표 이미지로 진열을 요청하면 AI 서버를 거치지 않고 승인 대기가 된다
    Given 기업 K의 등록 건 D1 최신 수정본의 대표 이미지가 기업 K가 올린 이미지 I1이고
    And D1 최신 수정본의 최신 내용 검사가 pass이고
    When 기업 K가 D1의 진열을 요청하면
    Then 진열 요청은 접수됨이다
    And D1의 상태는 pending이다
    And 진열 요청 동안 AI 서버에 보낸 요청은 없다
