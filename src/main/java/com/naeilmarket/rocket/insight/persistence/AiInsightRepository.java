package com.naeilmarket.rocket.insight.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * AI 인사이트 완료 결과 {@code "aiInsight"}의 PostgreSQL 저장소(ROC-203, 공통 ADR-053).
 *
 * <p>
 * 행은 추가만 하고 고치거나 지우지 않는다. 같은 {@code jobId}나 같은 (기업, 상품, 기간, 접수일)의 행이 이미 있으면
 * {@code on conflict do nothing}으로 건너뛰어, 같은 작업의 완료를 동시에 본 조회가 둘이어도 행은 하나다. 호출마다 짧은 자기 트랜잭션(자동
 * 커밋)이라 AI 호출·잠금 대기 동안 DB 연결을 잡지 않는다.
 */
@Component
public class AiInsightRepository {

	private static final String COLUMNS = "\"companyId\", \"productId\", \"fromDate\", \"toDate\", \"jobId\", \"traceId\", "
			+ "result::text as result, \"requestedAt\", \"requestedDate\", \"completedAt\"";

	private final JdbcTemplate jdbc;

	private final JsonMapper jsonMapper;

	public AiInsightRepository(JdbcTemplate jdbc, JsonMapper jsonMapper) {
		this.jdbc = jdbc;
		this.jsonMapper = jsonMapper;
	}

	/**
	 * 결과를 저장한다. 같은 jobId나 같은 날 같은 키의 행이 있으면 아무것도 하지 않는다.
	 * @return 새로 넣었으면 {@code true}
	 */
	public boolean insertIfAbsent(AiInsight insight) {
		int inserted = this.jdbc.update("insert into \"aiInsight\" (\"companyId\", \"productId\", \"fromDate\", "
				+ "\"toDate\", \"jobId\", \"traceId\", result, \"requestedAt\", \"requestedDate\", \"completedAt\") "
				+ "values (?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?) on conflict do nothing", insight.companyId(),
				insight.productId(), insight.fromDate(), insight.toDate(), insight.jobId(), insight.traceId(),
				this.jsonMapper.writeValueAsString(insight.result()), utc(insight.requestedAt()),
				insight.requestedDate(), utc(insight.completedAt()));
		return inserted > 0;
	}

	/** 그 작업의 결과. */
	public Optional<AiInsight> findByJobId(String jobId) {
		return first(this.jdbc.query("select " + COLUMNS + " from \"aiInsight\" where \"jobId\" = ?", this::map,
				jobId));
	}

	/** 같은 기업·상품·기간을 그 날짜(KST)에 접수한 결과. */
	public Optional<AiInsight> findRequestedOn(UUID companyId, UUID productId, LocalDate fromDate, LocalDate toDate,
			LocalDate requestedDate) {
		return first(this.jdbc.query("select " + COLUMNS + " from \"aiInsight\" where \"companyId\" = ? and "
				+ "\"productId\" = ? and \"fromDate\" = ? and \"toDate\" = ? and \"requestedDate\" = ?", this::map,
				companyId, productId, fromDate, toDate, requestedDate));
	}

	private AiInsight map(ResultSet rs, int rowNum) throws SQLException {
		return new AiInsight(rs.getObject("companyId", UUID.class), rs.getObject("productId", UUID.class),
				rs.getObject("fromDate", LocalDate.class), rs.getObject("toDate", LocalDate.class),
				rs.getString("jobId"), rs.getString("traceId"), this.jsonMapper.readTree(rs.getString("result")),
				rs.getObject("requestedAt", OffsetDateTime.class).toInstant(),
				rs.getObject("requestedDate", LocalDate.class),
				rs.getObject("completedAt", OffsetDateTime.class).toInstant());
	}

	private static <T> Optional<T> first(List<T> rows) {
		return rows.stream().findFirst();
	}

	/** timestamptz 정밀도(마이크로초)로 자른 UTC 시각. 저장 값이 넘긴 값과 같게 한다. */
	private static OffsetDateTime utc(Instant instant) {
		return OffsetDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
	}

}
