package com.naeilmarket.rocket.common.security;

import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 비밀번호 해시 계산과 검증. 가입(ROC-107)과 로그인(ROC-109)이 함께 쓴다.
 * 로그인은 계정이 없을 때도 비교 시간을 맞추는 {@link #matchesOrDummy}를 쓴다.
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

	// 없는 아이디로 로그인할 때 비교할 해시. 같은 인코더·파라미터로 만들어 비교 시간이 실제 계정과 같다.
	private volatile String dummyHash;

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

	/**
	 * 로그인용 비교. 계정이 없어({@code passwordHash}가 {@code null}) 비교할 해시가 없어도 더미 해시와 한 번 비교하고
	 * {@code false}를 돌려준다. 응답 시간 차이로 아이디가 있는지 드러나지 않게 하기 위해서다(ROC-109).
	 */
	public boolean matchesOrDummy(String rawPassword, String passwordHash) {
		if (passwordHash != null) {
			return matches(rawPassword, passwordHash);
		}
		String dummy = dummyHash();
		withPermit(() -> this.encoder.matches(rawPassword, dummy));
		return false;
	}

	/**
	 * 기동이 끝나면 더미 해시를 미리 만든다. 첫 번째 없는 아이디 로그인만 해시 계산이 한 번 더 들어 느려지는 것을 막는다.
	 */
	@EventListener(ApplicationReadyEvent.class)
	void prepareDummyHash() {
		dummyHash();
	}

	private String dummyHash() {
		String hash = this.dummyHash;
		if (hash == null) {
			synchronized (this) {
				hash = this.dummyHash;
				if (hash == null) {
					hash = encode(UUID.randomUUID().toString());
					this.dummyHash = hash;
				}
			}
		}
		return hash;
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
