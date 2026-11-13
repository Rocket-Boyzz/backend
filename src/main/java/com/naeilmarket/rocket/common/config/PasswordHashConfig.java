package com.naeilmarket.rocket.common.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.scrypt.SCryptPasswordEncoder;

import com.naeilmarket.rocket.common.security.PasswordHasher;

/**
 * 비밀번호 해시(08 보안: scrypt 해시로만 저장). 서비스 코드는 이 Bean을 직접 쓰지 않고
 * 동시 계산 수를 제한하는 {@link PasswordHasher}를 쓴다.
 *
 * <p>scrypt 파라미터는 문서에 정해진 값이 없어 Spring Security 5.8 기본값을 쓴다.
 * spring-security-crypto 7.1.2에서 만든 해시를 풀어 확인한 값: N=2^16(65536), r=8, p=1,
 * 키 32바이트, 솔트 16바이트. 해시 하나에 메모리 약 64MiB(128·N·r)를 쓴다.
 * 해시 문자열에 파라미터가 함께 저장되므로 나중에 값을 바꿔도 기존 해시는 그대로 검증된다.
 */
@Configuration(proxyBeanMethods = false)
public class PasswordHashConfig {

	@Bean
	PasswordEncoder passwordEncoder() {
		return SCryptPasswordEncoder.defaultsForSpringSecurity_v5_8();
	}

}
