package com.naeilmarket.rocket.event;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class JdbcBehaviorEventRecorder implements BehaviorEventRecorder {

	private static final String INSERT_SQL = """
			insert into "behaviorEvent" (id, "eventType", "consumerId", "productId", "categoryId", "ageGroup", gender,
			  "presentedPrice", quantity, "virtualOrderId", "occurredAt")
			values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			""";

	private final JdbcTemplate jdbc;

	public JdbcBehaviorEventRecorder(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	@Transactional
	public BehaviorEventRecordResult record(List<NewBehaviorEvent> events) {
		for (NewBehaviorEvent event : events) {
			this.jdbc.update(INSERT_SQL, (ps) -> bind(ps, event));
		}
		return new BehaviorEventRecordResult(events.stream().map(NewBehaviorEvent::id).toList(), List.of());
	}

	private static void bind(PreparedStatement ps, NewBehaviorEvent event) throws SQLException {
		ps.setObject(1, event.id());
		ps.setString(2, event.eventType().code());
		ps.setObject(3, event.consumerId());
		ps.setObject(4, event.productId());
		ps.setInt(5, event.categoryId());
		ps.setString(6, event.ageGroup().label());
		ps.setString(7, event.gender().label());
		ps.setInt(8, event.presentedPrice());
		ps.setObject(9, event.quantity(), Types.INTEGER);
		ps.setObject(10, event.virtualOrderId(), Types.OTHER);
		ps.setObject(11, OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC));
	}

}
