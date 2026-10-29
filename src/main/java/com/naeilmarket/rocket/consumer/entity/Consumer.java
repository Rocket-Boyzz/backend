package com.naeilmarket.rocket.consumer.entity;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 소비자 계정(consumer). 연령대·성별은 고객군 분석에 쓰는 필수값이고 그 밖의 개인 정보는 받지 않는다.
 */
@Entity
@Table(name = "consumer")
public class Consumer {

	static final String STATUS_ACTIVE = "active";

	static final String STATUS_WITHDRAWN = "withdrawn";

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(nullable = false)
	private String nickname;

	@Convert(converter = AgeGroup.Converter.class)
	@Column(nullable = false)
	private AgeGroup ageGroup;

	@Convert(converter = Gender.Converter.class)
	@Column(nullable = false)
	private Gender gender;

	@Column(nullable = false)
	private String status;

	// DB 기본값 now()로 채운다.
	@Generated
	@Column(nullable = false, insertable = false, updatable = false)
	private Instant createdAt;

	private Instant lastLoginAt;

	protected Consumer() {
	}

	public Consumer(String nickname, AgeGroup ageGroup, Gender gender) {
		this.nickname = nickname;
		this.ageGroup = ageGroup;
		this.gender = gender;
		this.status = STATUS_ACTIVE;
	}

	public UUID getId() {
		return this.id;
	}

	public String getNickname() {
		return this.nickname;
	}

	public AgeGroup getAgeGroup() {
		return this.ageGroup;
	}

	public Gender getGender() {
		return this.gender;
	}

	public String getStatus() {
		return this.status;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

	public Instant getLastLoginAt() {
		return this.lastLoginAt;
	}

	public boolean isWithdrawn() {
		return STATUS_WITHDRAWN.equals(this.status);
	}

}
