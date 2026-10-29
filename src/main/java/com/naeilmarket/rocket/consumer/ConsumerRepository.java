package com.naeilmarket.rocket.consumer;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ConsumerRepository extends JpaRepository<Consumer, UUID> {

	boolean existsByNickname(String nickname);

}
