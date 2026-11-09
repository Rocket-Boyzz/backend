Feature: AI 상품 등록 도우미
  기업이 상품 등록을 시작할 때 AI가 돕는다. 1차 분석(한 줄 소개 → 카테고리·요소·외부 트렌드)과
  2차 설명 초안(기업 입력 → 소비자용 설명 초안과 브랜드·부적절 내용 검사)으로 나뉜다.
  AI는 기업이 입력한 사실(가격·용량 등)을 바꾸지 않고, 검사에 걸린 초안을 다시 만들지 않는다.
  근거: ADR-013(202 + 작업 조회), ADR-014(금지어 초안 재생성 없음), ADR-017(입력 보호), AI 서버 API 명세서 §5,
  ai 저장소 ADR 2026-11-05 상품 설명 초안 생성(ROC-89)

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
