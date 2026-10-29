package com.naeilmarket.rocket.common.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.scrypt.SCryptPasswordEncoder;

/**
 * 비밀번호 해시(08 보안: scrypt 해시로만 저장).
 *
 * <p>scrypt 파라미터는 문서에 정해진 값이 없어 Spring Security 5.8 기본값
 * (N=2^16, r=8, p=1, 키 32바이트, 솔트 16바이트)을 쓴다. 해시 문자열에 파라미터가 함께 저장되므로
 * 나중에 값을 바꿔도 기존 해시는 그대로 검증된다.
 */
@Configuration(proxyBeanMethods = false)
public class PasswordHashConfig {

	@Bean
	PasswordEncoder passwordEncoder() {
		return SCryptPasswordEncoder.defaultsForSpringSecurity_v5_8();
	}

}
