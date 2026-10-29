# rocket

내일의 장 일반 서비스 API(Spring Boot) 시작 템플릿입니다. ecommerce project - rocketboyzz.

## 구성

| 항목 | 값 |
|---|---|
| Spring Boot | 4.1.2 |
| Java | 21 |
| 빌드 | Gradle (Groovy DSL), wrapper 9.8.2 |
| 패키지 | `com.naeilmarket.rocket` |
| DB | PostgreSQL 17, 스키마는 Flyway 마이그레이션(`src/main/resources/db/migration`) |
| 의존성 | Spring Web MVC, Validation, Spring Data JPA, Flyway, PostgreSQL JDBC, Actuator, DevTools, Spring Security Crypto·Bouncy Castle(scrypt 비밀번호 해시), Testcontainers(테스트) |

## 실행

필요한 것: Java 21, Docker.

1. 환경변수 파일을 만듭니다. `.env`는 커밋하지 않습니다.

   ```bash
   cp .env.example .env
   ```

   `.env`에 값을 채웁니다. `DB_URL`은 `jdbc:postgresql://localhost:<DB_PORT>/<DB_NAME>` 형식입니다. 5432 포트를 이미 쓰고 있으면 `DB_PORT`와 `DB_URL`의 포트를 함께 바꿉니다.

   | 키 | 내용 |
   |---|---|
   | `DB_NAME` | compose가 만드는 DB 이름 |
   | `DB_PORT` | 호스트에 열 포트(비우면 5432) |
   | `DB_URL` | 애플리케이션 JDBC URL |
   | `DB_USERNAME`, `DB_PASSWORD` | DB 계정. compose가 같은 값으로 계정을 만듭니다 |

2. 로컬 PostgreSQL 17을 띄웁니다.

   ```bash
   docker compose up -d
   ```

3. 애플리케이션을 실행합니다. `.env`를 읽어 DB에 접속하고, 기동할 때 Flyway가 아직 적용되지 않은 마이그레이션을 적용합니다.

   ```bash
   ./gradlew bootRun
   ```

배포 환경에서는 `.env` 대신 같은 이름의 환경변수(`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`)를 넣습니다. 접속 정보에는 기본값이 없어서 값이 없으면 기동하지 않습니다(`'url' must start with "jdbc"` 오류).

DB를 지우고 처음부터 다시 만들려면 `docker compose down -v`로 볼륨까지 지운 뒤 다시 띄웁니다.

| 주소 | 내용 |
|---|---|
| `GET http://localhost:8080/api/v1/hello?name=장보기왕` | 샘플 API |
| `POST http://localhost:8080/api/v1/hello` (`{"name":"장보기왕"}`) | 요청 본문 검증 샘플 |
| `http://localhost:8080/actuator/health` | 상태 확인 |
| `POST http://localhost:8080/api/v1/companies` | 기업 가입(비회원). 응답 `{ "company": { id, name, maskedBizRegNo } }` |

테스트:

```bash
./gradlew test
```

DB가 필요한 테스트(`@SpringBootTest`)는 Testcontainers로 `postgres:17` 컨테이너를 띄우므로 Docker가 실행 중이어야 합니다. compose DB가 아니라 테스트용으로 띄운 빈 컨테이너에 접속합니다. `@WebMvcTest`는 DB 없이 돕니다.

## DB 스키마

- 마이그레이션 파일: `src/main/resources/db/migration/V<번호>__<설명>.sql`. 적용된 파일은 고치지 않고, 바꿀 내용은 다음 번호 파일로 추가합니다.
- 표·컬럼 이름은 camelCase라 SQL에서 큰따옴표로 감쌉니다(`select "productId" from "behaviorEvent"`). JPA는 필드 이름을 그대로 큰따옴표로 쓰도록 설정했습니다(`application.properties`).
- Hibernate는 스키마를 만들지 않고(`ddl-auto=validate`) 엔티티가 마이그레이션 결과와 맞는지만 검사합니다.
- 엔티티를 만들 때는 표 이름과 연관 컬럼 이름을 직접 적습니다. 적지 않으면 클래스 `Consumer`가 표 `"Consumer"`로, 연관 필드가 `consumer_id`로 매핑되어 기동할 때 검사에 실패합니다.
  - `@Table(name = "productDraft")`, `@JoinColumn(name = "companyId")`
- DB 스키마를 바꾸면 Confluence 데이터 스키마 문서도 함께 고칩니다.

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
src/main/resources/db/migration/
└── V1__init_schema.sql                      초기 스키마(표 15개)

src/main/java/com/naeilmarket/rocket/
├── RocketApplication.java
├── controller/HelloController.java        샘플 API (기능 API를 만들면 삭제)
├── consumer/                                소비자 계정·로그인 수단 엔티티, 가입 서비스(ConsumerSignupService)
├── company/                                 기업 계정 엔티티, 가입 API(CompanyController)·서비스, 사업자등록번호 형식·마스킹
└── common/
    ├── error/ErrorCode.java                 공통·기능별 오류 코드와 HTTP 상태
    ├── error/BusinessException.java         업무 규칙 위반 예외
    ├── error/ErrorResponse.java             { "error": { ... } } 응답 형식
    ├── error/GlobalExceptionHandler.java    예외 → 공통 오류 형식
    ├── persistence/UniqueConstraints.java   UNIQUE 제약 위반 → 업무 오류 코드 변환용
    ├── security/PasswordHashConfig.java     scrypt PasswordEncoder
    ├── security/PasswordHasher.java         해시 계산·검증, 동시 계산 수 제한(rocket.password-hash.max-concurrent)
    └── web/RequestIdFilter.java             requestId 발급, X-Request-Id 헤더
```

## 다음 단계

설계 문서(데이터 스키마·아키텍처) 기준으로 다음 의존성이 더 필요합니다.

- Spring Security와 JWT(소비자·기업·운영자 역할 구분)
- Spring Data Redis(AI 작업 상태·중복 요청 방지), RestClient(AI 서버 호출)
- S3 업로드(AWS SDK)
