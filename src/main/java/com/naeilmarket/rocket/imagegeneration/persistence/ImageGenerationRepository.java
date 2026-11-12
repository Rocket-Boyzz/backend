package com.naeilmarket.rocket.imagegeneration.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 대표 이미지 생성 기록 {@code "productImageGeneration"}의 PostgreSQL 저장소(ROC-303). 호출마다 짧은 자기 트랜잭션(자동 커밋)이라 AI 호출·
 * 저장소 업로드 동안 DB 연결을 잡지 않는다. 여러 쓰기를 한 트랜잭션으로 묶어야 하면 호출하는 쪽이 {@code TransactionTemplate}으로 감싼다.
 *
 * <p>
 * 시각은 DB 기본값이 아니라 호출하는 쪽(앱 시계)이 넘긴다. 하루 상한(Asia/Seoul 날짜)과 10분 판단이 같은 시계를 쓰게 하려는 것이다.
 * 기업 ID를 조건에 함께 넣어, 다른 기업이 같은 그룹 uuid를 써도 서로의 기록이 섞이지 않게 한다.
 */
@Component
public class ImageGenerationRepository {

	private static final String COLUMNS = "id, \"companyId\", \"generationGroupId\", \"inputHash\", \"aiJobId\", status, "
			+ "\"productImageId\", \"createdAt\", \"completedAt\"";

	private final JdbcTemplate jdbc;

	public ImageGenerationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 요청 기록을 추가한다. */
	public ImageGeneration insert(UUID companyId, UUID groupId, String inputHash, String aiJobId,
			ImageGenerationStatus status, Instant createdAt) {
		UUID id = UUID.randomUUID();
		this.jdbc.update("insert into \"productImageGeneration\" (id, \"companyId\", \"generationGroupId\", "
				+ "\"inputHash\", \"aiJobId\", status, \"createdAt\") values (?, ?, ?, ?, ?, ?, ?)", id, companyId,
				groupId, inputHash, aiJobId, status.dbValue(), utc(createdAt));
		return new ImageGeneration(id, companyId, groupId, inputHash, aiJobId, status, null, truncate(createdAt), null);
	}

	/** 그 기업의 그 그룹의 기록 전부(시도한 순서). */
	public List<ImageGeneration> findByGroup(UUID companyId, UUID groupId) {
		return this.jdbc.query("select " + COLUMNS + " from \"productImageGeneration\" where \"companyId\" = ? "
				+ "and \"generationGroupId\" = ? order by \"createdAt\", id", this::map, companyId, groupId);
	}

	/** 그 AI 작업의 기록. 같은 AI 작업 ID가 여럿이면(생기지 않아야 한다) 가장 늦은 것. */
	public Optional<ImageGeneration> findByAiJobId(String aiJobId) {
		return this.jdbc
			.query("select " + COLUMNS + " from \"productImageGeneration\" where \"aiJobId\" = ? "
					+ "order by \"createdAt\" desc, id desc limit 1", this::map, aiJobId)
			.stream()
			.findFirst();
	}

	/**
	 * 그 기업이 [from, to) 사이에 요청한 기록의 수(하루 상한 판정). <b>상태와 무관하게 모두 센다</b>: {@code failed}와 10분이 지난
	 * {@code requested}(결과를 조회하지 않은 요청)도 센다(사용자 결정 2026-11-12). 하루 상한은 새 그룹을 만들어 그룹당 횟수를 우회하는 것과 결과를
	 * 조회하지 않고 반복 요청하는 것을 막는 안전장치라 끊긴 요청도 비용이 나갔을 수 있다고 본다. 그룹당 횟수({@code ImageGenerationLimits})와
	 * 달리 {@code failed}를 돌려주지 않는다.
	 */
	public int countBetween(UUID companyId, Instant fromInclusive, Instant toExclusive) {
		Integer count = this.jdbc.queryForObject("select count(*) from \"productImageGeneration\" where \"companyId\" = ? "
				+ "and \"createdAt\" >= ? and \"createdAt\" < ?", Integer.class, companyId, utc(fromInclusive),
				utc(toExclusive));
		return (count != null) ? count : 0;
	}

	/**
	 * 같은 그룹에서 이 기록보다 먼저 시도한 {@code failed}가 아닌 기록의 수. 이 시도가 몇 번째인지({@code attemptNo} = 이 값 + 1) 정하는 데
	 * 쓴다. 이 기록 자신의 상태와 무관하다.
	 */
	public int countCountedBefore(ImageGeneration attempt) {
		Integer count = this.jdbc.queryForObject("select count(*) from \"productImageGeneration\" where \"companyId\" = ? "
				+ "and \"generationGroupId\" = ? and status <> 'failed' and \"createdAt\" < ? and id <> ?",
				Integer.class, attempt.companyId(), attempt.groupId(), utc(attempt.createdAt()), attempt.id());
		return (count != null) ? count : 0;
	}

	/**
	 * 그 기업의 {@code requested}로 {@code cutoff} 이전(같은 시각 포함)에 요청한 기록을 {@code failed}로 바꾼다(10분이 지난 기록은 실패로 본다).
	 * @return 바꾼 행 수
	 */
	public int expireStale(UUID companyId, Instant cutoff) {
		return this.jdbc.update("update \"productImageGeneration\" set status = 'failed' where \"companyId\" = ? "
				+ "and status = 'requested' and \"createdAt\" <= ?", companyId, utc(cutoff));
	}

	/** 아직 {@code requested}인 그 AI 작업의 기록을 {@code failed}로 바꾼다. 이미 끝난 기록은 건드리지 않는다. */
	public int markFailedByAiJobId(String aiJobId) {
		return this.jdbc.update("update \"productImageGeneration\" set status = 'failed' where \"aiJobId\" = ? "
				+ "and status = 'requested'", aiJobId);
	}

	/** 아직 {@code requested}인 기록을 {@code failed}로 바꾼다. 이미 끝난 기록은 건드리지 않는다. */
	public int markFailed(UUID id) {
		return this.jdbc.update("update \"productImageGeneration\" set status = 'failed' where id = ? "
				+ "and status = 'requested'", id);
	}

	/**
	 * 기록을 완료로 바꾸고 저장한 이미지를 연결한다. {@code requested}뿐 아니라 10분이 지나 {@code failed}가 된 기록도 완료로 바꾼다(그 뒤 완료가
	 * 확인되면 정상 저장한다). 이미 완료한 기록은 바꾸지 않는다.
	 * @return 바꾼 행 수. 0이면 이미 완료했거나 기록이 없다
	 */
	public int markCompleted(UUID id, UUID productImageId, Instant completedAt) {
		return this.jdbc.update("update \"productImageGeneration\" set status = 'completed', \"productImageId\" = ?, "
				+ "\"completedAt\" = ? where id = ? and status in ('requested', 'failed')", productImageId,
				utc(completedAt), id);
	}

	private ImageGeneration map(ResultSet rs, int rowNum) throws SQLException {
		OffsetDateTime completedAt = rs.getObject("completedAt", OffsetDateTime.class);
		return new ImageGeneration(rs.getObject("id", UUID.class), rs.getObject("companyId", UUID.class),
				rs.getObject("generationGroupId", UUID.class), rs.getString("inputHash"), rs.getString("aiJobId"),
				ImageGenerationStatus.fromDb(rs.getString("status")), rs.getObject("productImageId", UUID.class),
				rs.getObject("createdAt", OffsetDateTime.class).toInstant(),
				(completedAt != null) ? completedAt.toInstant() : null);
	}

	/** timestamptz 정밀도(마이크로초)로 자른 UTC 시각. 저장 값이 넘긴 값과 같게 한다. */
	private static OffsetDateTime utc(Instant instant) {
		return OffsetDateTime.ofInstant(truncate(instant), ZoneOffset.UTC);
	}

	private static Instant truncate(Instant instant) {
		return instant.truncatedTo(ChronoUnit.MICROS);
	}

}
