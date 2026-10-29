package com.naeilmarket.rocket.consumer.persistence;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.entity.ConsumerIdentity;
import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

public interface ConsumerRepository extends JpaRepository<Consumer, UUID> {

	boolean existsByNickname(String nickname);

	/**
	 * 로그인 수단(provider + providerUid)에 연결된 소비자. 같은 제공자의 같은 고유 ID만 같은 계정이다.
	 */
	@Query("select i.consumer from ConsumerIdentity i where i.provider = :provider and i.providerUid = :providerUid")
	Optional<Consumer> findByIdentity(@Param("provider") OAuthProvider provider,
			@Param("providerUid") String providerUid);

	/**
	 * 로그인 성공 시각을 기록한다. 제공자 호출이 끝난 뒤 짧은 트랜잭션(update 한 번)으로 실행한다.
	 */
	@Transactional
	@Modifying
	@Query("update Consumer c set c.lastLoginAt = :loggedInAt where c.id = :id")
	int updateLastLoginAt(@Param("id") UUID id, @Param("loggedInAt") Instant loggedInAt);

}
