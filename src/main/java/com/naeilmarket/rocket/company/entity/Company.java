package com.naeilmarket.rocket.company.entity;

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
 * 기업 계정(company). 기업 하나 = 로그인 계정 하나. 비밀번호는 scrypt 해시로만 저장한다(08).
 */
@Entity
@Table(name = "company")
public class Company {

	static final String STATUS_ACTIVE = "active";

	static final String STATUS_SUSPENDED = "suspended";

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(nullable = false)
	private String name;

	// 숫자 10자리 원문. 응답에는 BizRegNo.mask 값만 쓴다.
	@Column(nullable = false)
	private String bizRegNo;

	@Column(nullable = false)
	private String loginId;

	@Column(nullable = false)
	private String passwordHash;

	@Column(nullable = false)
	private String status;

	// DB 기본값 now()로 채운다.
	@Generated
	@Column(nullable = false, insertable = false, updatable = false)
	private Instant createdAt;

	private Instant lastLoginAt;

	protected Company() {
	}

	public Company(String name, String bizRegNo, String loginId, String passwordHash) {
		this.name = name;
		this.bizRegNo = bizRegNo;
		this.loginId = loginId;
		this.passwordHash = passwordHash;
		this.status = STATUS_ACTIVE;
	}

	public UUID getId() {
		return this.id;
	}

	public String getName() {
		return this.name;
	}

	public String getBizRegNo() {
		return this.bizRegNo;
	}

	public String getLoginId() {
		return this.loginId;
	}

	public String getPasswordHash() {
		return this.passwordHash;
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

	public boolean isSuspended() {
		return STATUS_SUSPENDED.equals(this.status);
	}

	// 로그·예외 메시지에 사업자등록번호·비밀번호 해시가 섞이지 않게 한다(API 명세서 §13).
	@Override
	public String toString() {
		return "Company[id=" + this.id + "]";
	}

}
