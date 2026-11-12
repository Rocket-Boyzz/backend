package com.naeilmarket.rocket.common.config;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.naeilmarket.rocket.TestcontainersConfiguration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-319: DB 연결 풀(Hikari) 최대 크기를 main {@code application.properties}에 직접 적은 값(20)으로 확인한다. 테스트 설정
 * ({@code src/test/resources/config/application.properties})은 이 값을 덮어쓰지 않으므로 기본값(10)이 아니라 main 설정이 실제로 적용돼야 한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class DataSourcePoolTests {

	@Autowired
	private DataSource dataSource;

	@Test
	@DisplayName("ROC-319: Hikari 연결 풀 최대 크기는 20이다(기본값 10이 아니다)")
	void maximumPoolSizeIsTwenty() throws Exception {
		HikariDataSource hikari = this.dataSource.unwrap(HikariDataSource.class);

		assertThat(hikari.getMaximumPoolSize()).isEqualTo(20);
	}

}
