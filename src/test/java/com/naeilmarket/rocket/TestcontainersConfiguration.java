package com.naeilmarket.rocket;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import com.naeilmarket.rocket.support.TestClockConfiguration;

/**
 * DB가 필요한 테스트용 PostgreSQL 컨테이너. 운영과 같은 PostgreSQL 17을 띄워
 * Flyway 마이그레이션과 PostgreSQL 전용 문법(text[], jsonb, 부분 인덱스)을 그대로 검증한다.
 * 같은 구성을 쓰는 테스트는 Spring 테스트 컨텍스트 캐시로 컨테이너 하나를 함께 쓴다.
 * 시계({@link TestClockConfiguration})도 여기서 함께 가져와, 시계를 멈춰야 하는 테스트가 따로 컨텍스트를 만들지 않게 한다.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(TestClockConfiguration.class)
public class TestcontainersConfiguration {

	private static final DockerImageName POSTGRES_IMAGE = DockerImageName.parse("postgres:17");

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(POSTGRES_IMAGE);
	}

}
