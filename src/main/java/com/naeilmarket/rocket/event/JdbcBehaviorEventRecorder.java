package com.naeilmarket.rocket.event;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * {@link BehaviorEventRecorder}의 PostgreSQL 구현.
 *
 * <p>
 * 이벤트를 {@code insert ... on conflict (id) do nothing returning id}로 넣어 새로 들어간 id만 돌려받고, 넣지 못한
 * id는 저장된 행을 읽어 내용을 비교한다. 같은 id가 다른 트랜잭션에서 아직 커밋되지 않았으면 PostgreSQL이 그 트랜잭션이
 * 끝날 때까지 기다렸다가 판단하고, 그 뒤의 select는 커밋된 행을 보므로(READ COMMITTED) 동시에 들어와도 한 번만
 * 저장되고 분류가 맞다. 여러 묶음이 같은 id들을 서로 다른 순서로 넣으며 교착되지 않도록 id 순서로 넣는다.
 */
@Component
public class JdbcBehaviorEventRecorder implements BehaviorEventRecorder {

	private static final String INSERT_PREFIX = """
			insert into "behaviorEvent" (id, "eventType", "consumerId", "productId", "categoryId", "ageGroup", gender,
			  "presentedPrice", quantity, "virtualOrderId", "occurredAt")
			values\s""";

	private static final String INSERT_ROW = "(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

	private static final String INSERT_SUFFIX = " on conflict (id) do nothing returning id";

	private static final int COLUMNS_PER_ROW = 11;

	/**
	 * 한 insert 문에 넣는 최대 행 수. PostgreSQL 바인드 변수 한도(65,535개)를 넘지 않게 나눈다.
	 */
	private static final int MAX_ROWS_PER_INSERT = 1000;

	private static final String SELECT_STORED_SQL = """
			select id, "eventType", "consumerId", "productId", "presentedPrice", quantity, "virtualOrderId", "occurredAt"
			from "behaviorEvent"
			where id = any(?)
			""";

	private static final String REPEATED_ID_MESSAGE = "한 요청에 같은 이벤트 id가 두 번 이상 있습니다.";

	private final JdbcTemplate jdbc;

	public JdbcBehaviorEventRecorder(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	@Transactional
	public BehaviorEventRecordResult record(List<NewBehaviorEvent> events) {
		if (events.isEmpty()) {
			return new BehaviorEventRecordResult(List.of(), List.of());
		}
		rejectRepeatedIds(events);
		List<NewBehaviorEvent> normalized = events.stream().map(JdbcBehaviorEventRecorder::toDbPrecision).toList();
		Set<UUID> inserted = insertIgnoringExisting(normalized);

		rejectConflicts(normalized.stream().filter((event) -> !inserted.contains(event.id())).toList());

		List<UUID> saved = new ArrayList<>();
		List<UUID> duplicates = new ArrayList<>();
		for (NewBehaviorEvent event : normalized) {
			(inserted.contains(event.id()) ? saved : duplicates).add(event.id());
		}
		return new BehaviorEventRecordResult(saved, duplicates);
	}

	/**
	 * 한 묶음 안에 같은 id가 두 번 이상 있으면 어느 것을 저장할지 정할 수 없으므로 저장 전에 묶음 전체를 거부한다.
	 */
	private static void rejectRepeatedIds(List<NewBehaviorEvent> events) {
		Set<UUID> seen = new HashSet<>();
		Set<String> repeated = new LinkedHashSet<>();
		for (NewBehaviorEvent event : events) {
			if (!seen.add(event.id())) {
				repeated.add(event.id().toString());
			}
		}
		if (!repeated.isEmpty()) {
			throw new BusinessException(ErrorCode.INVALID_EVENT, REPEATED_ID_MESSAGE,
					Map.of(EVENT_IDS_DETAIL, List.copyOf(repeated)));
		}
	}

	/**
	 * occurredAt을 timestamptz 정밀도(마이크로초)로 자른다. 그대로 보내면 드라이버·DB가 반올림해 저장하므로,
	 * 저장 값과 비교 값을 같은 규칙으로 맞추려고 서버가 먼저 자른다.
	 */
	private static NewBehaviorEvent toDbPrecision(NewBehaviorEvent event) {
		Instant truncated = event.occurredAt().truncatedTo(ChronoUnit.MICROS);
		if (truncated.equals(event.occurredAt())) {
			return event;
		}
		return new NewBehaviorEvent(event.id(), event.eventType(), event.consumerId(), event.productId(),
				event.categoryId(), event.ageGroup(), event.gender(), event.presentedPrice(), event.quantity(),
				event.virtualOrderId(), truncated);
	}

	/**
	 * 이미 같은 id가 있는 행은 건너뛰고 넣은 뒤, 새로 넣은 id를 돌려준다.
	 */
	private Set<UUID> insertIgnoringExisting(List<NewBehaviorEvent> events) {
		List<NewBehaviorEvent> byId = events.stream().sorted(Comparator.comparing(NewBehaviorEvent::id)).toList();
		Set<UUID> inserted = new HashSet<>();
		for (int from = 0; from < byId.size(); from += MAX_ROWS_PER_INSERT) {
			List<NewBehaviorEvent> chunk = byId.subList(from, Math.min(from + MAX_ROWS_PER_INSERT, byId.size()));
			String sql = INSERT_PREFIX + String.join(", ", Collections.nCopies(chunk.size(), INSERT_ROW))
					+ INSERT_SUFFIX;
			inserted.addAll(this.jdbc.query(sql, (ps) -> {
				for (int i = 0; i < chunk.size(); i++) {
					bind(ps, i * COLUMNS_PER_ROW, chunk.get(i));
				}
			}, (rs, rowNum) -> rs.getObject(1, UUID.class)));
		}
		return inserted;
	}

	/**
	 * 넣지 못한(이미 저장된) 이벤트 중 내용이 다른 것이 있으면 거부한다. 예외로 트랜잭션이 롤백되어 이번 묶음에서 새로
	 * 넣은 행도 남지 않는다.
	 */
	private void rejectConflicts(List<NewBehaviorEvent> notInserted) {
		if (notInserted.isEmpty()) {
			return;
		}
		Map<UUID, ComparedContent> stored = selectStored(notInserted.stream().map(NewBehaviorEvent::id).toList());
		List<String> conflictIds = new ArrayList<>();
		for (NewBehaviorEvent event : notInserted) {
			ComparedContent existing = stored.get(event.id());
			if (existing == null) {
				// on conflict로 건너뛴 id는 커밋된 행이 있어야 한다. 행동 이벤트는 지우지 않으므로 여기 오면 서버 오류다.
				throw new IllegalStateException("behaviorEvent row missing after insert conflict");
			}
			if (!existing.equals(ComparedContent.of(event))) {
				conflictIds.add(event.id().toString());
			}
		}
		if (!conflictIds.isEmpty()) {
			throw new BusinessException(ErrorCode.EVENT_ID_CONFLICT, ErrorCode.EVENT_ID_CONFLICT.message(),
					Map.of(EVENT_IDS_DETAIL, conflictIds));
		}
	}

	private Map<UUID, ComparedContent> selectStored(List<UUID> ids) {
		Map<UUID, ComparedContent> stored = new HashMap<>();
		this.jdbc.query((connection) -> {
			PreparedStatement ps = connection.prepareStatement(SELECT_STORED_SQL);
			ps.setArray(1, connection.createArrayOf("uuid", ids.toArray()));
			return ps;
		}, (ResultSet rs) -> {
			stored.put(rs.getObject("id", UUID.class), ComparedContent.of(rs));
		});
		return stored;
	}

	private static void bind(PreparedStatement ps, int offset, NewBehaviorEvent event) throws SQLException {
		ps.setObject(offset + 1, event.id());
		ps.setString(offset + 2, event.eventType().code());
		ps.setObject(offset + 3, event.consumerId());
		ps.setObject(offset + 4, event.productId());
		ps.setInt(offset + 5, event.categoryId());
		ps.setString(offset + 6, event.ageGroup().label());
		ps.setString(offset + 7, event.gender().label());
		ps.setInt(offset + 8, event.presentedPrice());
		ps.setObject(offset + 9, event.quantity(), Types.INTEGER);
		ps.setObject(offset + 10, event.virtualOrderId(), Types.OTHER);
		ps.setObject(offset + 11, OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC));
	}

	/**
	 * 같은 id의 재전송이 같은 이벤트인지 판단할 때 비교하는 값. 클라이언트가 보낸 값과 토큰에서 온 consumerId만 비교한다.
	 * 서버가 그때그때 채우는 ageGroup·gender·categoryId·receivedAt은 재전송 사이에 바뀔 수 있어 넣지 않는다.
	 */
	private record ComparedContent(String eventType, UUID consumerId, UUID productId, int presentedPrice,
			Integer quantity, UUID virtualOrderId, Instant occurredAt) {

		static ComparedContent of(NewBehaviorEvent event) {
			return new ComparedContent(event.eventType().code(), event.consumerId(), event.productId(),
					event.presentedPrice(), event.quantity(), event.virtualOrderId(), event.occurredAt());
		}

		static ComparedContent of(ResultSet rs) throws SQLException {
			return new ComparedContent(rs.getString("eventType"), rs.getObject("consumerId", UUID.class),
					rs.getObject("productId", UUID.class), rs.getInt("presentedPrice"),
					rs.getObject("quantity", Integer.class), rs.getObject("virtualOrderId", UUID.class),
					rs.getObject("occurredAt", OffsetDateTime.class).toInstant());
		}

	}

}
