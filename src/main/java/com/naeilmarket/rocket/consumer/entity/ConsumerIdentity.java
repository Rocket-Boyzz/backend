package com.naeilmarket.rocket.consumer.entity;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 소비자 로그인 수단("consumerIdentity"). 같은 provider + providerUid는 계정 하나에만 연결된다.
 */
@Entity
@Table(name = "consumerIdentity")
public class ConsumerIdentity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "consumerId", nullable = false)
	private Consumer consumer;

	@Convert(converter = OAuthProvider.Converter.class)
	@Column(nullable = false)
	private OAuthProvider provider;

	@Column(nullable = false)
	private String providerUid;

	// DB 기본값 now()로 채운다.
	@Generated
	@Column(nullable = false, insertable = false, updatable = false)
	private Instant createdAt;

	protected ConsumerIdentity() {
	}

	public ConsumerIdentity(Consumer consumer, OAuthProvider provider, String providerUid) {
		this.consumer = consumer;
		this.provider = provider;
		this.providerUid = providerUid;
	}

	public UUID getId() {
		return this.id;
	}

	public Consumer getConsumer() {
		return this.consumer;
	}

	public OAuthProvider getProvider() {
		return this.provider;
	}

	public String getProviderUid() {
		return this.providerUid;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

}
