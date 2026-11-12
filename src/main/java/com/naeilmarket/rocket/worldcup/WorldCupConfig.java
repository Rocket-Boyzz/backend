package com.naeilmarket.rocket.worldcup;

import java.util.Random;
import java.util.random.RandomGenerator;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 월드컵 후보 섞기에 쓰는 난수원. 여러 요청이 함께 쓰므로 스레드에 안전한 {@link Random}이고, 순서를 예측할 수 없게 할 보안 목적은
 * 없어 {@code SecureRandom}은 쓰지 않는다. 테스트는 시드를 준 {@link Random}을 서비스에 직접 넘긴다.
 */
@Configuration(proxyBeanMethods = false)
class WorldCupConfig {

	static final String RANDOM_BEAN = "worldCupRandom";

	@Bean(RANDOM_BEAN)
	RandomGenerator worldCupRandom() {
		return new Random();
	}

}
