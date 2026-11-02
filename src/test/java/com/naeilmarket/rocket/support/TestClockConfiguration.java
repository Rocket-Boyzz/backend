package com.naeilmarket.rocket.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 테스트 컨텍스트의 시계를 {@link MutableClock}으로 바꾼다. 운영 시계 빈({@code ClockConfig})보다 앞서도록 {@link Primary}로 둔다.
 * {@code TestcontainersConfiguration}이 가져오므로 그 설정을 쓰는 모든 테스트가 같은 컨텍스트(캐시)를 함께 쓴다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestClockConfiguration {

	@Bean
	@Primary
	MutableClock testClock() {
		return new MutableClock();
	}

}
