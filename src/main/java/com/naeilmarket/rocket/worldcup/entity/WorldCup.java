package com.naeilmarket.rocket.worldcup.entity;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

/**
 * 상품 월드컵("worldCup", ROC-286, 공통 ADR-070). 월드컵은 기업만 만든다(ROC-316, V15).
 *
 * <p>
 * 제목의 앞뒤 공백 정리와 1~30자·설명 40자 검사, 후보 8개 검사, 후보가 자사 상품인지 확인은 만드는 서비스가 한다.
 * DB는 길이, 기업 필수(NOT NULL·외래 키), (상태, 닫은 시각) 짝만 막는다(V13·V15).
 */
@Entity
@Table(name = "worldCup")
public class WorldCup {

	public static final String STATUS_OPEN = "open";

	public static final String STATUS_CLOSED = "closed";

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(nullable = false)
	private String title;

	private String description;

	@Column(nullable = false, updatable = false)
	private UUID companyId;

	@Column(nullable = false)
	private String status;

	// DB 기본값 now()로 채운다.
	@Generated
	@Column(nullable = false, insertable = false, updatable = false)
	private Instant createdAt;

	// 닫혔을 때만 값이 있다. 닫는 경로가 생기면 status와 함께 바꾼다(V13 CHECK worldCup_closedAt_check).
	private Instant closedAt;

	protected WorldCup() {
	}

	private WorldCup(String title, String description, UUID companyId) {
		this.title = title;
		this.description = description;
		this.companyId = Objects.requireNonNull(companyId, "월드컵은 기업만 만든다: companyId가 필요하다");
		this.status = STATUS_OPEN;
	}

	/** 기업 월드컵. 토큰의 기업 ID로 만든다. */
	public static WorldCup byCompany(String title, String description, UUID companyId) {
		return new WorldCup(title, description, companyId);
	}

	public UUID getId() {
		return this.id;
	}

	public String getTitle() {
		return this.title;
	}

	public String getDescription() {
		return this.description;
	}

	public UUID getCompanyId() {
		return this.companyId;
	}

	public String getStatus() {
		return this.status;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

	public Instant getClosedAt() {
		return this.closedAt;
	}

}
