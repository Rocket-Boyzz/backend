package com.naeilmarket.rocket.event;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link BehaviorEventRecorder}의 PostgreSQL 구현.
 *
 * <p>
 * 이벤트를 {@code insert ... on conflict (id) do nothing returning id}로 넣어 새로 들어간 id만 돌려받는다.
 * 같은 id가 다른 트랜잭션에서 아직 커밋되지 않았으면 PostgreSQL이 그 트랜잭션이 끝날 때까지 기다렸다가 판단하므로,
 * 동시에 들어와도 한 번만 저장된다. 여러 묶음이 같은 id들을 서로 다른 순서로 넣으며 교착되지 않도록 id 순서로 넣는다.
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
		Set<UUID> inserted = insertIgnoringExisting(events);

		List<UUID> saved = new ArrayList<>();
		List<UUID> duplicates = new ArrayList<>();
		for (NewBehaviorEvent event : events) {
			(inserted.contains(event.id()) ? saved : duplicates).add(event.id());
		}
		return new BehaviorEventRecordResult(saved, duplicates);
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

}
