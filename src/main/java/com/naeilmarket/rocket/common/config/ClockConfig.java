package com.naeilmarket.rocket.common.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 애플리케이션 시계. "오늘"에 따라 결과가 달라지는 코드(대시보드 운영 기간의 끝 등)는 {@code Instant.now()} 대신 이 빈을 받는다. 테스트는
 * 멈출 수 있는 시계로 바꿔 실행한 날과 관계없이 같은 결과를 확인한다.
 *
 * <p>
 * DB에 저장하는 시각(승인 때 {@code listedAt}, 내리기 때 {@code updatedAt} 등)은 지금처럼 DB 시계를 쓴다. 두 시계는 서버 시간 동기화
 * 범위에서만 차이가 난다.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

}
