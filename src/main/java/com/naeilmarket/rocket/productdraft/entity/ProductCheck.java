package com.naeilmarket.rocket.productdraft.entity;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 문구 검사 결과("productCheck"). 기업 수정본 하나에 대한 검사 한 번의 결과다(ADR 2026-10-29-content-check).
 *
 * <p>
 * 수정본 저장 때마다 새 행을 추가하고 고치지 않는다({@link Immutable}). {@code checkedAt}은 DB 기본값에 맡기지 않고 만들 때 넣는다.
 * DB가 채운 값은 INSERT 뒤 엔티티에 다시 읽히지 않아 응답에 {@code null}로 나간다.
 */
@Entity
@Table(name = "productCheck")
@Immutable
public class ProductCheck {

	public static final String RESULT_PASS = "pass";

	public static final String RESULT_FAIL = "fail";

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(nullable = false)
	private UUID productRevisionId;

	@Column(nullable = false)
	private String result;

	// PostgreSQL jsonb. 걸린 표현과 위치 목록: [{ text, field, start, end }]
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(nullable = false)
	private List<Map<String, Object>> hits;

	@Column(nullable = false)
	private Instant checkedAt;

	protected ProductCheck() {
	}

	/**
	 * @param hits 걸린 표현. 비어 있으면 pass, 하나라도 있으면 fail
	 */
	public ProductCheck(UUID productRevisionId, List<Map<String, Object>> hits, Instant checkedAt) {
		this.productRevisionId = productRevisionId;
		this.result = hits.isEmpty() ? RESULT_PASS : RESULT_FAIL;
		this.hits = List.copyOf(hits);
		this.checkedAt = checkedAt;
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

	public boolean isPass() {
		return RESULT_PASS.equals(this.result);
	}

	public List<Map<String, Object>> getHits() {
		return this.hits;
	}

	public Instant getCheckedAt() {
		return this.checkedAt;
	}

}
