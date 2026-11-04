package com.naeilmarket.rocket.bdd;

import io.cucumber.spring.CucumberContextConfiguration;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.support.FakeAiServerConfiguration;

/**
 * 시나리오가 쓰는 Spring 컨텍스트. API 테스트와 같은 구성(PostgreSQL 17 Testcontainers, 가짜 AI 서버 {@link FakeAiServerConfiguration})을
 * 써서 컨텍스트 캐시를 함께 쓴다. 이 설정은 이 클래스 하나에만 둔다.
 */
@CucumberContextConfiguration
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, FakeAiServerConfiguration.class })
class CucumberSpringConfiguration {

}
