package com.naeilmarket.rocket.productdraft;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 문구 검사 결과("productCheck"). 지금은 등록 건 상세에서 최신 결과를 보여 주려고 읽기만 한다.
 * 검사 실행과 행 생성은 ROC-129에서 붙인다.
 */
@Entity
@Table(name = "productCheck")
@Immutable
public class ProductCheck {

	@Id
	private UUID id;

	@Column(nullable = false)
	private UUID productRevisionId;

	@Column(nullable = false)
	private String result;

	// PostgreSQL jsonb. 걸린 표현과 위치 목록. 항목 모양은 ROC-129에서 정하므로 그대로 옮긴다.
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(nullable = false)
	private List<Map<String, Object>> hits;

	@Column(nullable = false)
	private Instant checkedAt;

	protected ProductCheck() {
	}

	public UUID getId() {
		return this.id;
	}

	public UUID getProductRevisionId() {
		return this.productRevisionId;
	}

	public String getResult() {
		return this.result;
	}

	public List<Map<String, Object>> getHits() {
		return this.hits;
	}

	public Instant getCheckedAt() {
		return this.checkedAt;
	}

}
