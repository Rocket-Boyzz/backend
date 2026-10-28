package com.naeilmarket.rocket.consumer;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ConsumerIdentityRepository extends JpaRepository<ConsumerIdentity, UUID> {

	boolean existsByProviderAndProviderUid(OAuthProvider provider, String providerUid);

}
