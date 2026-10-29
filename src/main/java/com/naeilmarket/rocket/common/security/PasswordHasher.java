package com.naeilmarket.rocket.common.security;

import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 비밀번호 해시 계산과 검증. 가입(ROC-107)과 로그인(ROC-109)이 함께 쓴다.
 *
 * <p>scrypt는 해시 하나에 메모리 약 64MiB와 CPU를 쓰므로, 동시에 계산하는 수를
 * {@code rocket.password-hash.max-concurrent}(기본 4)로 제한한다. 꽉 차면 공정 Semaphore로
 * 들어온 순서대로 기다린다. 대기 상한과 초과 시 오류 코드는 문서에 없어 두지 않았다.
 *
 * <p>호출하는 쪽은 DB 트랜잭션 밖에서 부른다. 해시 계산·대기 동안 커넥션을 잡지 않기 위해서다.
 */
@Component
public class PasswordHasher {

	private final PasswordEncoder encoder;

	private final Semaphore permits;

	public PasswordHasher(PasswordEncoder encoder,
			@Value("${rocket.password-hash.max-concurrent:4}") int maxConcurrent) {
		if (maxConcurrent < 1) {
			throw new IllegalArgumentException("rocket.password-hash.max-concurrent must be at least 1");
		}
		this.encoder = encoder;
		this.permits = new Semaphore(maxConcurrent, true);
	}

	public String encode(String rawPassword) {
		return withPermit(() -> this.encoder.encode(rawPassword));
	}

	public boolean matches(String rawPassword, String passwordHash) {
		return withPermit(() -> this.encoder.matches(rawPassword, passwordHash));
	}

	private <T> T withPermit(Supplier<T> task) {
		try {
			this.permits.acquire();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while waiting for a password hash permit", ex);
		}
		try {
			return task.get();
		}
		finally {
			this.permits.release();
		}
	}

}
