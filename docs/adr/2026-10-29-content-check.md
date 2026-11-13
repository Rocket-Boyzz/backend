# 문구 검사(금지어) 규칙과 진열 요청 차단

- 상태: 확정(일부 대체됨 → 2026-11-03-revision-key-features.md: 검사 대상 필드·진열 요청 필수 텍스트)
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-129(에픽 06-11), Confluence 백엔드 API 명세서 §6(수정본 저장·진열 요청) · 데이터 스키마 productCheck · 공통 ADR-017(D-09, 미정 S-10) · AIR-004 · AC-06 · BR-003 · FR-017·BR-017, `2026-10-29-product-draft-api.md`, `2026-10-29-product-review-submit-approve.md`

## 배경
ADR-017은 "진열 요청은 최신 수정본의 최신 내용 검사가 `pass`일 때만 가능"하고 "실제 브랜드명·상표는 규칙으로 검사"(D-09)한다고 정했지만, 금지어 목록과 검사 세부 규칙(S-10)은 미정이다.
API 명세서 §6은 수정본 저장 때마다 문구 검사를 하고(AIR-004) 응답에 `productCheck { result, hits[{ text, field, start, end }], checkedAt }`를 싣는다고 했고, 진열 요청은 필수 정보·대표 이미지가 있고 최신 수정본의 최신 검사가 pass여야 하며 아니면 400 `CONTENT_CHECK_FAILED`(`details.hits`)라고 했다.
ROC-113·ROC-114는 이 검사를 ROC-129로 미뤄 두었다(저장 응답 `productCheck`는 null, 진열 요청은 검사하지 않음). 완료 기준 "누락 또는 미통과 상태에서는 진열 요청이 처리되지 않는다"를 맞추려면 목록 관리 방식과 매칭 규칙을 지금 정해야 했다.

## 결정

### 금지어 목록
- 설정 파일 목록이다. 기본 위치 `src/main/resources/content-check/banned-terms.txt`, 설정 `rocket.content-check.banned-terms-location`(Spring 리소스 경로: `classpath:…`, `file:…`)으로 바꿀 수 있다.
- 형식: 한 줄에 하나, `#`으로 시작하는 줄은 주석, 빈 줄 무시, UTF-8(BOM 무시). 앞뒤 공백은 뺀다. 공백을 뺀 소문자 기준으로 같은 금지어는 하나만 남긴다.
- 기동 때 한 번 읽는다. 바꾸면 다시 기동해야 반영된다. 파일이 없으면 기동하지 않는다(검사 없이 진열 요청이 통과하지 않게). 금지어가 하나도 없으면 모든 검사가 pass이고 기동 때 WARN 로그를 한 번 남긴다.
- **초기 목록은 예시이고 S-10 확정 전 팀 검토 대상이다**(파일 맨 위 주석). 실제 국내 식품·음료 브랜드·대표 상품명만 넣고 일반 명사는 넣지 않았다. 사용자가 준 예시 목록에서 일반 명사와 겹치는 이름을 다음처럼 바꿨다.
  - `대상` 제외: "대상 고객", "선물 대상" 같은 일반 표현에 걸린다. 대상의 브랜드는 `청정원`만 둔다.
  - `백설` 제외: 떡 이름 "백설기"에 걸린다. CJ 브랜드는 `CJ`·`햇반`으로 둔다.
  - 리뷰에서 실제 오탐이 확인되어 더 뺐다: `비비고`(동사 "비비고": "잘 비비고 드세요"), `빙그레`(부사: "빙그레 웃게"), `해태`(일반 명사, "해태(김)"), `불닭`(일반 요리명: "불닭 소스"), `종가집`(일반 명사: "종가집 손맛"). 목록 파일 맨 위 주석 "뺀 것"에 이유와 함께 적었다.
  - `남양` → `남양유업`: 지명 "남양주"에 걸린다.
  - `동원` → `동원F&B`·`동원참치`: "총동원" 등에 걸린다.
  - `팔도` → `팔도비빔면`: "전국 팔도" 같은 일반 표현에 걸린다. `왕뚜껑`은 둔다.
- 금지어 관리 API·운영자 관리 화면은 만들지 않는다.

### 검사 대상과 매칭 규칙 (`contentcheck.BannedTermMatcher`, `productdraft.ProductCheckService`)
- 대상 필드와 순서: `name` → `keyFeatures` → `description` → `keywords`의 각 원소(`keywords[0]`, `keywords[1]`, …) → `unitLabel`. 저장된 값(정리 뒤의 값: name·unitLabel·keyFeatures·description은 앞뒤 공백 제거, keywords는 빈 원소 제거)을 검사한다. (ROC-172 전에는 `name` → `companyDescription` → `description`(있으면) → …였다. V7 전 검사 행의 hits에는 `companyDescription`이 이력으로 남는다 → `2026-11-03-revision-key-features.md`)
- 대소문자를 가리지 않는다(글자마다 `Character.toLowerCase`, 글자 수가 바뀌지 않게).
- 문자열 안의 공백 문자를 무시한 부분 일치다. "신 라 면"도 "신라면"에 걸린다. 공백 문자는 `Character.isWhitespace` 또는 `Character.isSpaceChar`(공백·탭·줄바꿈·NBSP·전각 공백 U+3000 등)다. 목록 쪽 금지어의 공백도 같은 기준으로 뺀다.
- **단, 원문에서 공백을 하나라도 건너뛴 일치는 그 구간의 시작이 원문 토큰(공백으로 나뉜 덩어리)의 시작이고 끝이 토큰의 끝일 때만 hit로 인정한다.** "신 라 면 맛"의 "신 라 면"은 걸리고, 띄어 쓴 다른 낱말에 걸친 일치("청정 원료"의 청정원, "홍삼 양갱"의 삼양, "식사 조리"의 사조, "구워진 라면"의 진라면, "훈제오리 온가족"의 오리온)는 걸리지 않는다. 공백 없이 붙은 일치("신라면을", "청정원료")는 부분 일치 그대로다.
- 위치 `start`·`end`는 원문 문자열 기준 UTF-16 인덱스(start 포함, end 제외)다. 명세 예시 "OO라면"이 0~4인 것과 같은 방식이다. `text`는 원문에서 그 범위를 잘라 낸 부분이라 사이 공백을 포함한다("신 라 면").
- 영문·숫자(ASCII)로만 된 3자 이하 짧은 금지어(예: `CJ`)는 원문에서 바로 앞 글자와 바로 뒤 글자가 영문·숫자가 아닐 때만 걸린다(단어 경계, 오탐 방지). "CJ 제일"·"CJ제일"·"(CJ)"는 걸리고 "CJK"·"ABCJ"·"CJ1"은 걸리지 않는다. 경계는 원문의 이웃 글자로 본다(공백을 무시한 문자열의 이웃이 아니다).
- 겹치는 다른 금지어는 각자 걸린다(예: 목록에 "진라면"과 "라면"이 있으면 둘 다). 같은 위치의 중복 hit는 하나만 남긴다.
- 정렬: 위 필드 순서, 같은 필드 안에서는 start, 그다음 end.
- hit가 없으면 `pass`, 하나라도 있으면 `fail`.

### 수정본 저장(ROC-113 API)
- 저장할 때마다 같은 트랜잭션에서 검사하고 `productCheck` 행(`result`, `hits` jsonb `[{ text, field, start, end }]`, `checkedAt`)을 남긴다. 응답 `productCheck`를 채운다(지금까지 null). 상세의 `latestProductCheck`도 이 행으로 채워진다.
- **금지어가 있어도 저장은 201로 성공한다.** 차단은 진열 요청에서 한다.
- `checkedAt`은 DB 기본값(now())에 맡기지 않고 `clock_timestamp()`로 매겨 엔티티에 넣는다. 수정본 `createdAt`과 같은 시계이고, DB가 채운 값은 INSERT 뒤 엔티티에 다시 읽히지 않아 응답에 null로 나가기 때문이다.
- `ProductCheck` 엔티티는 계속 `@Immutable`(행을 고치지 않음)이고, 생성자와 `@GeneratedValue(UUID)`만 더했다. 스키마는 바꾸지 않았다(마이그레이션 없음).

### 진열 요청(ROC-114 submit)
- 확인 순서(앞에서 걸린 하나만 응답): 404 `DRAFT_NOT_FOUND` → 403 `FORBIDDEN_COMPANY` → 헤더 400 `INVALID_INPUT` → 같은 키 재생 → 상태 409 → 400 `NO_REVISION` → **400 `REQUIRED_FIELD_MISSING`** → **400 `CONTENT_CHECK_FAILED`**.
- `REQUIRED_FIELD_MISSING`: 최신 수정본의 `name`·`unitLabel`·`keyFeatures`·`description`(ROC-172 전에는 `companyDescription`)이 비었거나(공백뿐 포함), 대표 이미지 행이 없거나, 이 등록 건 기업이 올린 이미지가 아니면(다른 기업·운영 제작 이미지) 빠진 항목을 모두 `details.fields`(`field`, `reason`)에 담는다. 수정본 저장 때 이미 강제하지만, 저장 뒤 바뀐 데이터나 다른 경로의 수정본으로 진열 요청되지 않게 한 번 더 본다. `categoryId`·`price`·`mainProductImageId` 컬럼은 NOT NULL이라 값 자체가 빠질 수는 없다. 다른 기업 이미지여도 이미지 ID·기업 정보는 응답에 넣지 않는다.
- `CONTENT_CHECK_FAILED`: 최신 수정본의 가장 최근 검사(checkedAt 내림차순, 같으면 id 내림차순)가 pass가 아니면 400, `details` = `{ "hits": [그 검사의 hits] }`. 이전 수정본의 검사 결과는 보지 않는다.
- 검사 행이 없는 최신 수정본(ROC-129 이전에 저장된 것): 진열 요청의 **첫 단계로 별도 트랜잭션**에서 검사해 행을 커밋하고, 이어지는 진열 요청 트랜잭션이 그 결과로 판단한다. 그래서 fail로 진열 요청이 롤백돼도 검사 행은 남는다.
  - 첫 단계는 등록 건 행을 잠그고, 토큰 기업의 등록 건일 때만 검사한다. 없는 등록 건·다른 기업의 등록 건이면 아무것도 쓰지 않는다(404·403은 다음 단계가 응답한다). 헤더 검사·재생보다 앞서 실행되지만 소유 확인 뒤라 다른 기업 데이터에는 손대지 않는다.
  - 진열 요청 트랜잭션 안에서 새 트랜잭션(REQUIRES_NEW)을 열지 않은 이유: 요청 하나가 연결을 두 개 잡아, 동시 요청이 많으면 연결 풀이 고갈돼 서로 기다릴 수 있다. 두 트랜잭션을 차례로 실행하면 연결은 언제나 하나다.
  - 방어 코드: 첫 단계 커밋과 진열 요청 트랜잭션의 등록 건 잠금 사이에 API 밖 경로(DB 직접 수정 등)로 검사 없는 수정본이 최신이 되면, 진열 요청 트랜잭션에서 검사한다. 이때 fail이면 검사 행도 진열 요청과 함께 롤백된다. API의 수정본 저장은 언제나 검사 행을 함께 남기므로 정상 흐름에서는 생기지 않는다(`ProductReviewApiTests.submitStepChecksRevisionWithoutCheck`).
  - 첫 단계의 소유 판정은 `Ownership.isOwnedBy`로, 다음 단계 `Ownership.requireOwnedBy`와 같은 규칙을 예외 없이 쓴다.
- 멱등 처리: 필수값·문구 검사는 `IdempotencyService.execute`의 작업 안에서 확인한다. 실패하면 기존 동작대로 멱등 기록이 롤백되어, 고친 수정본을 저장한 뒤 같은 키로 다시 요청하면 다시 실행돼 201이 된다. 재생(같은 키의 성공한 요청)은 검사하지 않고 처음 응답을 준다.

### 오류 코드 추가(`ErrorCode`, 공통 코드 뒤)
- `CONTENT_CHECK_FAILED`(400) "최신 수정본에 금지어가 남아 있습니다. 감지된 표현을 고쳐 다시 저장해 주세요." 이름은 명세 그대로, 메시지는 명세에 없어 정했다.
- 진열 요청의 필수값·이미지 누락은 명세의 `REQUIRED_FIELD_MISSING`(ROC-113에서 추가)을 다시 쓴다.

## 고려한 대안
- 금지어를 DB 표로 관리: 관리 화면·API·권한이 함께 필요하고 S-10이 미정이라, 확정 전까지는 배포 때 바꾸는 설정 파일로 두었다.
- 공백을 무시하지 않는 단순 부분 일치: "신 라 면"처럼 띄어 써서 피해 갈 수 있다.
- 모든 금지어에 단어 경계 적용: 한국어는 조사·붙여 쓰기("신라면을", "농심표")가 많아 경계를 두면 놓친다. 짧은 영문 약어만 오탐이 커서 그 경우에만 경계를 둔다.
- 수정본 저장 자체를 금지어로 거부: 명세가 저장 응답에 fail 결과를 싣는다고 했고, 기업이 초안을 잃지 않게 저장은 받고 진열 요청에서 막는다.
- 검사 행이 없는 수정본을 진열 요청 트랜잭션 안에서만 검사: fail이면 행이 롤백돼 검사 기록이 남지 않는다. 남기려면 별도 트랜잭션이 필요해 위처럼 차례로 실행했다.
- 진열 요청 시 언제나 다시 검사(저장된 검사 무시): 명세가 "최신 수정본의 최신 검사"를 기준으로 했고, 목록이 바뀐 뒤의 재검사 정책은 정하지 않았다(확인 필요).

## 영향
- 바뀌는 것: backend `contentcheck`(새 패키지: `BannedTermMatcher`·`ContentHit`·`ContentCheckConfig`·`ContentCheckProperties`), `productdraft`(`ProductCheckService` 추가, `ProductCheck` 쓰기 가능, 수정본 저장이 검사 결과를 돌려줌, `ProductReviewService.submit`이 두 트랜잭션으로 나뉘고 필수값·문구 검사 조건 추가), `ErrorCode`(1개), `common.security.Ownership`(`isOwnedBy`: requireOwnedBy와 같은 판정의 boolean 버전), `application.properties`(`rocket.content-check.banned-terms-location`), `src/main/resources/content-check/banned-terms.txt`, README(주소 표·「문구 검사」·구조).
- 마이그레이션은 바꾸지 않았다.
- frontend: 수정본 저장 응답 `productCheck`가 이제 null이 아니다. `result`가 `fail`이면 `hits[].field`·`start`·`end`로 해당 입력란의 표현을 표시한다(`keywords[i]`는 키워드 원소). 진열 요청의 `CONTENT_CHECK_FAILED`는 `error.details.hits`, `REQUIRED_FIELD_MISSING`은 `error.details.fields`로 안내한다.
- 수정해야 할 문서: 백엔드 API 명세서 §6(검사 대상 필드·매칭 규칙·hit 정렬, 진열 요청 확인 순서와 `REQUIRED_FIELD_MISSING` 재사용, `CONTENT_CHECK_FAILED` 메시지), 데이터 스키마 productCheck 설명("규칙 세부는 확인 중" → 이 ADR). 이 Task에서는 저장소 ADR·README만 고쳤다.
- 후속 작업: S-10 확정 때 목록·규칙 갱신, ROC-130(반려·재요청 — 재요청도 같은 검사 조건), ROC-132(진열 중 수정 차단).

## 확인 필요
- S-10 확정: 금지어 목록과 세부 규칙. 지금 목록은 예시이며 팀 검토가 필요하다.
- 목록 관리 주체(기획·운영·개발)와 운영자 관리 화면이 필요한지. 필요하면 DB 표·관리 API로 옮긴다.
- 목록이 바뀌었을 때 이미 저장된 수정본을 다시 검사할지(지금은 진열 요청이 최신 검사 결과를 그대로 쓴다. 바뀐 목록은 다음 저장부터 반영된다).
- 이미지 속 로고·브랜드는 이 검사로 잡지 않는다. 운영자 심사(사람 검수)에서 본다.
- AI 초안의 금지 표현(AIR-008)과의 관계: AI 서버가 초안 생성 때 거르는 표현과 이 목록을 같은 원본으로 둘지.
- 오탐 처리: 리뷰에서 확인된 오탐 10건("잘 비비고 드세요", "빙그레 웃게", "청정 원료", "홍삼 양갱", "식사 조리", "구워진 라면", "해태(김)", "불닭 소스", "종가집 손맛", "훈제오리 온가족")은 공백 건너뛴 일치의 토큰 규칙과 목록 정리로 없앴고, 기본 목록 회귀 테스트(`BannedTermMatcherTests.defaultListHasNoFalsePositive`)로 고정했다. 남은 오탐 가능성: 공백 없이 붙은 일반어("청정원료"의 청정원, "신라면세점"의 신라면, 동물 "너구리", "크라운" 모양 등). 기업이 이의 제기하거나 운영자가 예외를 둘 방법은 아직 없다. 정해야 한다.
- 유니코드 정규화: 지금은 정규화하지 않는다. NFD(조합형 자모)로 쓴 "신라면"은 완성형 금지어와 글자가 달라 걸리지 않는다(미탐). 무시하는 공백에 폭 없는 공백(U+200B) 같은 서식 문자는 들어 있지 않고, 전각 영문(ＣＪ)도 반각과 같게 보지 않는다. NFKC 정규화와 정규화 전후 인덱스 매핑(원문 위치 유지)을 포함한 우회 대응 범위는 S-10에서 정한다.
- 오류 코드 이름과 메시지는 제안이다. ROC-14에서 확정한다.
