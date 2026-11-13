# 행동 이벤트: 이미 저장된 id는 상품 확인보다 중복 판정이 먼저

- 상태: 확정
- 날짜: 2026-11-03
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-131(후속 수정), 공통 ADR-026 결정 1, Confluence 백엔드 API 명세서 §9(행동 이벤트) · FR-048, `2026-11-02-product-hide.md`(이 ADR이 일부 대체), `2026-10-29-confluence-spec-gaps.md`

## 배경
`2026-11-02-product-hide.md`는 `POST /events`가 상품 확인(없거나 내린 상품이면 400 `INVALID_EVENT`)을 id 중복 판정보다 먼저 하므로, 내리기 전에 저장된 이벤트를 내린 뒤 같은 id로 다시 보내면 202 `duplicates`가 아니라 400이라고 적고 코드를 그대로 뒀다.
공통 ADR-026 결정 1은 "이미 저장된 id: 내용을 비교하지 않고 저장하지 않는다. 응답 `duplicates`에 넣고"이고, 결과로 "frontend는 재전송할 때 중복 응답을 성공으로 처리"한다. 프론트가 전송 실패로 재시도하는 사이에 상품이 내려가면, 이미 저장된 이벤트가 400을 받아 공통 ADR과 다르게 동작했다. ADR 대조에서 이 차이가 나와 코드를 공통 ADR에 맞추기로 했다.

## 결정
- `BehaviorEventService.collect`의 순서: 소비자 확인 → 형식 검사(`ReceivedEventParser`) → **이미 저장된 id 조회** → 상품 확인 → 저장.
- 이미 저장된 id 조회: 묶음의 이벤트 id를 `select id from "behaviorEvent" where id = any(?)` 한 번으로 읽는다(배열 바인드 변수 하나, 묶음 건수 상한이 없어 PostgreSQL 바인드 변수 한도를 피한다. 상품 확인과 같은 방식).
- 이미 저장된 id의 이벤트
  - 내용(상품·발생 시각 등)을 비교하지 않고 상품 확인 대상에서 뺀다. 없거나 내린 상품을 가리켜도 거부하지 않는다.
  - 저장기(`BehaviorEventRecorder`)에 넘기지 않는다. 카테고리를 채울 수 없어(없거나 내린 상품) INSERT를 시도하면 NOT NULL `categoryId`를 어길 수 있다.
  - 응답 `duplicates`에 요청 순서대로, 묶음 안에서 반복된 횟수만큼 넣는다. 저장기의 규칙("처음 것이 이미 저장되어 있으면 처음 것도 duplicates")과 같다.
- 새 id(조회 때 저장되어 있지 않던 id)의 이벤트는 지금처럼 상품을 확인한다. 없거나 내린 상품을 가리키는 것이 하나라도 있으면 400 `INVALID_EVENT` + `details.eventIds`(새 id만, 요청 순서)로 묶음 전체를 거부한다(`2026-11-02-product-hide.md` 그대로).
- 응답 `saved`·`duplicates`는 저장기 결과와 이미 저장된 id를 요청 순서로 합쳐 만든다. 새 id는 저장기가 정한 대로(묶음 안 반복, 동시 요청으로 먼저 저장된 id는 duplicates) 따른다.
- 형식 검사는 여전히 가장 먼저다. 이미 저장된 id라도 형식이 틀리면 400 `INVALID_EVENT`다(id를 읽기 전에는 저장 여부를 볼 수 없고, 형식 오류 응답은 기존 그대로 둔다).

## 고려한 대안
- 지금 순서 유지(상품 확인 먼저) + 프론트가 400의 `eventIds`를 버림: 잃는 데이터는 없지만 공통 ADR-026 결정 1("이미 저장된 id는 `duplicates`")과 결과("중복 응답을 성공으로 처리")에 어긋난다.
- 저장기에 이미 저장된 이벤트도 넘겨 `on conflict do nothing`에 맡김: 내린 상품은 카테고리를 알 수 없어 `categoryId`를 채울 값이 없고, 임의 값을 넣으면 동시에 지워진 행이 있을 때 잘못된 값으로 들어갈 수 있다.
- 형식 검사보다 저장 여부 조회를 먼저: id가 없거나 UUID가 아닌 이벤트가 있어 조회 전에 형식 검사가 필요하다. 형식 오류 응답(`eventIds`·`eventIndexes`)을 바꾸지 않았다.

## 영향
- 바뀌는 것: `BehaviorEventService`(저장된 id 조회·결과 합치기), 테스트(`CompanyProductHideApiTests`의 내린 뒤 재전송 기대값 400 → 202 `duplicates`, 섞인 묶음 테스트 추가, `BehaviorEventApiTests`에 저장된 id의 상품 확인 생략 테스트 추가), README `POST /events`, `2026-11-02-product-hide.md`(상태 줄 일부 대체 표시·관련), `2026-10-29-confluence-spec-gaps.md`.
- 바꾸지 않은 것: `BehaviorEventRecorder`·`JdbcBehaviorEventRecorder`, 마이그레이션, 오류 코드.
- 묶음마다 `behaviorEvent` 기본 키 조회가 한 번 늘어난다.
- frontend: 재전송한 이벤트가 이미 저장돼 있으면 상품을 내린 뒤에도 202 `duplicates`를 받는다. 새 이벤트가 내린 상품을 가리키면 지금처럼 400 `details.eventIds`의 이벤트만 버린다.

## 확인 필요
- 저장 여부 조회와 저장기의 INSERT 사이에 다른 요청이 같은 id를 커밋하면, 그 id는 새 id로 보고 상품을 확인한다. 그 사이 상품이 내려졌으면 400이 될 수 있다(재전송과 내리기가 같은 순간에 겹칠 때만). 상품 확인 경쟁(`2026-11-02-product-hide.md`)과 같이 잠그지 않는다.
- 공통 ADR-026 결정 4의 오류 `details`는 `eventIds`만 적혀 있다. backend는 id를 읽을 수 없는 이벤트에 `eventIndexes`를 더 쓴다(`2026-10-29-confluence-spec-gaps.md`). 공통 ADR에 올릴지 ROC-14에서 정한다.
