package com.naeilmarket.rocket.productdraft.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.contentcheck.service.BannedTermMatcher;
import com.naeilmarket.rocket.contentcheck.service.ContentHit;
import com.naeilmarket.rocket.productdraft.entity.ProductCheck;
import com.naeilmarket.rocket.productdraft.entity.ProductRevision;
import com.naeilmarket.rocket.productdraft.persistence.ProductCheckRepository;

/**
 * 수정본 문구 검사(AIR-004, ADR-017, ADR 2026-10-29-content-check). 실제 브랜드명·상표를 금지어 목록으로 찾는다.
 *
 * <p>
 * 검사 대상 필드와 hit 정렬 순서: {@code name} → {@code companyDescription} → {@code description}(있으면) →
 * {@code keywords[0]}, {@code keywords[1]}, … → {@code unitLabel}. 같은 필드 안에서는 start·end 순.
 */
@Service
public class ProductCheckService {

	private final BannedTermMatcher matcher;

	private final ProductCheckRepository checks;

	private final JdbcTemplate jdbc;

	public ProductCheckService(BannedTermMatcher matcher, ProductCheckRepository checks, JdbcTemplate jdbc) {
		this.matcher = matcher;
		this.checks = checks;
		this.jdbc = jdbc;
	}

	/**
	 * 수정본을 검사하고 결과 행을 호출한 쪽의 트랜잭션에서 저장한다. 금지어가 있어도 예외를 던지지 않는다(차단은 진열 요청에서).
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public ProductCheck checkAndSave(ProductRevision revision) {
		List<Map<String, Object>> hits = findHits(revision).stream().map(ContentHit::toMap).toList();
		return this.checks.saveAndFlush(new ProductCheck(revision.getId(), hits, databaseNow()));
	}

	/** 검사 대상 필드를 정해진 순서로 검사한 hit 목록. */
	List<ContentHit> findHits(ProductRevision revision) {
		List<ContentHit> hits = new ArrayList<>();
		hits.addAll(this.matcher.find("name", revision.getName()));
		hits.addAll(this.matcher.find("companyDescription", revision.getCompanyDescription()));
		hits.addAll(this.matcher.find("description", revision.getDescription()));
		List<String> keywords = revision.getKeywords();
		for (int i = 0; i < keywords.size(); i++) {
			hits.addAll(this.matcher.find("keywords[" + i + "]", keywords.get(i)));
		}
		hits.addAll(this.matcher.find("unitLabel", revision.getUnitLabel()));
		return hits;
	}

	/**
	 * DB 시계(clock_timestamp). 수정본 createdAt과 같은 시계로 매겨, 같은 수정본의 검사를 여러 번 해도 checkedAt이 실행 순서를
	 * 따른다(now()는 트랜잭션 시작 시각).
	 */
	private Instant databaseNow() {
		Timestamp now = this.jdbc.queryForObject("select clock_timestamp()", Timestamp.class);
		return Objects.requireNonNull(now).toInstant();
	}

}
