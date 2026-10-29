package com.naeilmarket.rocket.operator.entity;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 운영자 계정(operator). 가입 API가 없고(ADR-009) 계정 생성 방식은 아직 정하지 않았다.
 * 비밀번호는 scrypt 해시로만 저장한다.
 */
@Entity
@Table(name = "operator")
public class Operator {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(nullable = false)
	private String loginId;

	@Column(nullable = false)
	private String passwordHash;

	// DB 기본값 now()로 채운다.
	@Generated
	@Column(nullable = false, insertable = false, updatable = false)
	private Instant createdAt;

	private Instant lastLoginAt;

	protected Operator() {
	}

	public UUID getId() {
		return this.id;
	}

	public String getLoginId() {
		return this.loginId;
	}

	public String getPasswordHash() {
		return this.passwordHash;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

	public Instant getLastLoginAt() {
		return this.lastLoginAt;
	}

	// 로그·예외 메시지에 비밀번호 해시가 섞이지 않게 한다.
	@Override
	public String toString() {
		return "Operator[id=" + this.id + "]";
	}

}
