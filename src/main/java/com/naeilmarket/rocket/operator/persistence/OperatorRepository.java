package com.naeilmarket.rocket.operator.persistence;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.operator.entity.Operator;

public interface OperatorRepository extends JpaRepository<Operator, UUID> {

	Optional<Operator> findByLoginId(String loginId);

	/**
	 * 로그인 성공 시각을 기록한다. 비밀번호 비교가 끝난 뒤 짧은 트랜잭션(update 한 번)으로 실행한다.
	 */
	@Transactional
	@Modifying
	@Query("update Operator o set o.lastLoginAt = :loggedInAt where o.id = :id")
	int updateLastLoginAt(@Param("id") UUID id, @Param("loggedInAt") Instant loggedInAt);

}
