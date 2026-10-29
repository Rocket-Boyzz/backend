# Java (backend 레포, Cucumber-JVM)

[SKILL.md](SKILL.md)의 규칙을 backend 레포에서 실행하는 방법이다. Spring Boot 4(Spring 7, JUnit 6) 기준이며 Cucumber 8.0.x가 이 조합으로 빌드된다.

## 설치와 폴더

`build.gradle`:
```groovy
dependencies {
	testImplementation platform('io.cucumber:cucumber-bom:8.0.4')
	testImplementation 'io.cucumber:cucumber-java'
	testImplementation 'io.cucumber:cucumber-spring'
	testImplementation 'io.cucumber:cucumber-junit-platform-engine'
	testImplementation 'org.junit.platform:junit-platform-suite'
}

tasks.named('test') {
	useJUnitPlatform()
	// 기본은 @todo 제외. -Dcucumber.filter.tags로 바꿔 실행할 수 있다.
	systemProperty 'cucumber.filter.tags', System.getProperty('cucumber.filter.tags', 'not @todo')
}
```

- `.feature`: `src/test/resources/features/<영역>.feature`
- 연결 코드: `src/test/java/com/naeilmarket/rocket/bdd/` 아래 영역별 `<영역>Steps.java`

실행 진입점 `src/test/java/com/naeilmarket/rocket/bdd/RunCucumberTest.java`:
```java
@Suite
@IncludeEngines("cucumber")
@SelectClasspathResource("features")
@ConfigurationParameter(key = GLUE_PROPERTY_NAME, value = "com.naeilmarket.rocket.bdd")
class RunCucumberTest {
}
```

Spring 컨텍스트 설정은 한 클래스(`bdd/CucumberSpringConfiguration.java`)에만 둔다. API 테스트와 같은 구성이라 컨텍스트 캐시를 함께 쓴다:
```java
@CucumberContextConfiguration
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CucumberSpringConfiguration {
}
```

로컬 실행에는 JDK 21과 Docker(Testcontainers PostgreSQL 17)가 필요하다. 없으면 PR의 CI 결과로 확인한다.

## 실행

| 목적 | 명령 |
|---|---|
| 전체 (CI와 같음, `@todo` 제외) | `./gradlew test` |
| `@todo`만 | `./gradlew test -Dcucumber.filter.tags="@todo"` |
| 한 TC | `./gradlew test -Dcucumber.filter.tags="@TC-EVT-001"` |

red 단계에서 정의되지 않은 문장은 실패로 끝나고, 콘솔에 연결 코드 뼈대(snippet)가 출력된다.

## 연결 코드 모양

```java
public class EventSteps {

	@Autowired
	private MockMvc mvc;

	private MvcResult result;

	@Given("이벤트 ID {string}로 상품 조회 이벤트를 한 번 보냈고")
	public void sentOnce(String eventId) throws Exception { ... }

	@When("같은 이벤트 ID로 한 번 더 보내면")
	public void sendAgain() throws Exception { ... }

	@Then("저장된 이벤트는 {int}건이다")
	public void savedCount(int expected) { ... }
}
```

- 단계 사이의 값은 Steps 클래스 필드로 넘긴다. cucumber-spring은 시나리오마다 새 인스턴스를 만든다.
- 문장의 값은 Cucumber Expressions(`{int}`, `{string}`)로 받는다.
