# rocket

내일의 장 일반 서비스 API(Spring Boot) 시작 템플릿입니다. ecommerce project - rocketboyzz.

## 구성

| 항목 | 값 |
|---|---|
| Spring Boot | 4.1.2 |
| Java | 21 |
| 빌드 | Gradle (Groovy DSL), wrapper 9.8.2 |
| 패키지 | `com.naeilmarket.rocket` |
| 의존성 | Spring Web MVC, Validation, Spring Data JPA, H2, Actuator, DevTools |

## 실행

```bash
./gradlew bootRun
```

| 주소 | 내용 |
|---|---|
| `GET http://localhost:8080/api/v1/hello?name=장보기왕` | 샘플 API |
| `POST http://localhost:8080/api/v1/hello` (`{"name":"장보기왕"}`) | 요청 본문 검증 샘플 |
| `http://localhost:8080/h2-console` | H2 콘솔 (JDBC URL `jdbc:h2:mem:rocket`, 사용자 `sa`) |
| `http://localhost:8080/actuator/health` | 상태 확인 |

테스트:

```bash
./gradlew test
```

## 오류 응답

모든 오류는 백엔드 API 명세서의 「공통 오류 형식」으로 나갑니다.

```json
{
  "error": {
    "code": "INVALID_INPUT",
    "message": "입력 값을 확인해 주세요.",
    "requestId": "req_7f3c21a9b0d4",
    "details": { "fields": [{ "field": "name", "reason": "size must be between 0 and 20" }] }
  }
}
```

`reason`은 Bean Validation 기본 메시지라서 JVM 언어 설정에 따라 영어나 한국어로 나옵니다.

- `requestId`는 요청마다 `RequestIdFilter`가 만들고, 응답 헤더 `X-Request-Id`와 로그에도 같은 값을 남깁니다.
- 업무 규칙 오류는 서비스 코드에서 `throw new BusinessException(ErrorCode.XXX)`로 던집니다.
- 기능별 오류 코드(`REQUIRED_FIELD_MISSING`, `FORBIDDEN_COMPANY`, `REVIEW_ALREADY_PENDING` 등)는 API 명세서의 각 API 오류 표를 보고 `ErrorCode`에 추가합니다.

## 구조

```
src/main/java/com/naeilmarket/rocket/
├── RocketApplication.java
├── controller/HelloController.java        샘플 API (기능 API를 만들면 삭제)
└── common/
    ├── error/ErrorCode.java                 공통 오류 코드와 HTTP 상태
    ├── error/BusinessException.java         업무 규칙 위반 예외
    ├── error/ErrorResponse.java             { "error": { ... } } 응답 형식
    ├── error/GlobalExceptionHandler.java    예외 → 공통 오류 형식
    └── web/RequestIdFilter.java             requestId 발급, X-Request-Id 헤더
```

## 다음 단계

설계 문서(데이터 스키마·아키텍처) 기준으로는 H2 대신 PostgreSQL 17을 쓰고, 다음 의존성이 더 필요합니다.

- Spring Security와 JWT(소비자·기업·운영자 역할 구분)
- PostgreSQL 드라이버, Flyway(스키마 이관), Testcontainers(PostgreSQL 전용 타입 테스트)
- Spring Data Redis(AI 작업 상태·중복 요청 방지), RestClient(AI 서버 호출)
- S3 업로드(AWS SDK), scrypt 비밀번호 해시(Bouncy Castle)
