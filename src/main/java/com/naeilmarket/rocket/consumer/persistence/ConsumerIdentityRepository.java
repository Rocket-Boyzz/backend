package com.naeilmarket.rocket.consumer.persistence;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.naeilmarket.rocket.consumer.entity.ConsumerIdentity;
import com.naeilmarket.rocket.consumer.entity.OAuthProvider;

public interface ConsumerIdentityRepository extends JpaRepository<ConsumerIdentity, UUID> {

	boolean existsByProviderAndProviderUid(OAuthProvider provider, String providerUid);

}
