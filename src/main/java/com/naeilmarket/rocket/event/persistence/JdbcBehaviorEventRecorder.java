package com.naeilmarket.rocket.event.persistence;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.event.entity.NewBehaviorEvent;

/**
 * {@link BehaviorEventRecorder}의 PostgreSQL 구현.
 *
 * <p>
 * 이벤트를 {@code insert ... on conflict (id) do nothing returning id}로 넣어 새로 들어간 id만 돌려받고, 넣지 못한
 * id는 내용과 관계없이 중복으로 본다. 같은 id가 다른 트랜잭션에서 아직 커밋되지 않았으면 PostgreSQL이 그 트랜잭션이
 * 끝날 때까지 기다렸다가, 커밋되면 건너뛰고 롤백되면 넣으므로 동시에 들어와도 한 번만 저장된다. 여러 묶음이 같은 id들을
 * 서로 다른 순서로 넣으며 교착되지 않도록 id 순서로 넣는다.
 *
 * <p>
 * receivedAt을 받지 않으면 insert에 그 열을 넣지 않아 DB 기본값 {@code now()}가 들어가고, 받으면 그 값을 넣는다.
 */
@Component
public class JdbcBehaviorEventRecorder implements BehaviorEventRecorder {

	/**
	 * 열 목록은 닫는 괄호 없이 둔다. receivedAt을 넣을 때만 그 열을 덧붙인다.
	 */
	private static final String INSERT_COLUMNS = "insert into \"behaviorEvent\" (id, \"eventType\", \"consumerId\", "
			+ "\"productId\", \"categoryId\", \"ageGroup\", gender, \"presentedPrice\", quantity, \"virtualOrderId\", "
			+ "\"occurredAt\"";

	private static final String INSERT_SUFFIX = " on conflict (id) do nothing returning id";

	/**
	 * receivedAt을 빼고 이벤트 하나가 쓰는 바인드 변수 수.
	 */
	private static final int EVENT_COLUMNS = 11;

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
		return recordWithReceivedAt(events, null);
	}

	@Override
	@Transactional
	public BehaviorEventRecordResult record(List<NewBehaviorEvent> events, Instant receivedAt) {
		Objects.requireNonNull(receivedAt, "receivedAt");
		// occurredAt과 같은 이유로 timestamptz 정밀도(마이크로초)로 자른다. 부르는 쪽이 넘긴 값과 저장 값이 같아야 한다.
		return recordWithReceivedAt(events, receivedAt.truncatedTo(ChronoUnit.MICROS));
	}

	/**
	 * @param receivedAt 마이크로초로 자른 수신 시각. {@code null}이면 DB 기본값 {@code now()}
	 */
	private BehaviorEventRecordResult recordWithReceivedAt(List<NewBehaviorEvent> events, Instant receivedAt) {
		if (events.isEmpty()) {
			return new BehaviorEventRecordResult(List.of(), List.of());
		}
		List<NewBehaviorEvent> normalized = events.stream().map(JdbcBehaviorEventRecorder::toDbPrecision).toList();
		Set<UUID> inserted = insertIgnoringExisting(firstOccurrences(normalized), receivedAt);

		// 새로 넣은 id는 묶음에서 처음 나온 것만 saved이고, 같은 id가 다시 나오면 반복된 횟수만큼 duplicates다.
		// 이미 저장되어 있던 id는 내용이 달라도 모두 duplicates이고 기존 행은 그대로 둔다(TC-EVT-003).
		Set<UUID> unclaimed = new HashSet<>(inserted);
		List<UUID> saved = new ArrayList<>();
		List<UUID> duplicates = new ArrayList<>();
		for (NewBehaviorEvent event : normalized) {
			(unclaimed.remove(event.id()) ? saved : duplicates).add(event.id());
		}
		return new BehaviorEventRecordResult(saved, duplicates);
	}

	/**
	 * 한 묶음 안에 같은 id가 여러 번 있으면 처음 나온 것만 저장 대상으로 남긴다(TC-EVT-003).
	 */
	private static List<NewBehaviorEvent> firstOccurrences(List<NewBehaviorEvent> events) {
		Set<UUID> seen = new HashSet<>();
		return events.stream().filter((event) -> seen.add(event.id())).toList();
	}

	/**
	 * occurredAt을 timestamptz 정밀도(마이크로초)로 자른다. 그대로 보내면 드라이버·DB가 반올림해 저장하므로, 저장되는
	 * 값을 예측할 수 있게 서버가 먼저 자른다.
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
	private Set<UUID> insertIgnoringExisting(List<NewBehaviorEvent> events, Instant receivedAt) {
		int columnsPerRow = (receivedAt != null) ? EVENT_COLUMNS + 1 : EVENT_COLUMNS;
		String columns = (receivedAt != null) ? INSERT_COLUMNS + ", \"receivedAt\")" : INSERT_COLUMNS + ")";
		String row = "(" + String.join(", ", Collections.nCopies(columnsPerRow, "?")) + ")";
		List<NewBehaviorEvent> byId = events.stream().sorted(Comparator.comparing(NewBehaviorEvent::id)).toList();
		Set<UUID> inserted = new HashSet<>();
		for (int from = 0; from < byId.size(); from += MAX_ROWS_PER_INSERT) {
			List<NewBehaviorEvent> chunk = byId.subList(from, Math.min(from + MAX_ROWS_PER_INSERT, byId.size()));
			String sql = columns + " values " + String.join(", ", Collections.nCopies(chunk.size(), row))
					+ INSERT_SUFFIX;
			inserted.addAll(this.jdbc.query(sql, (ps) -> {
				for (int i = 0; i < chunk.size(); i++) {
					int offset = i * columnsPerRow;
					bind(ps, offset, chunk.get(i));
					if (receivedAt != null) {
						ps.setObject(offset + EVENT_COLUMNS + 1, OffsetDateTime.ofInstant(receivedAt, ZoneOffset.UTC));
					}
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
