package com.naeilmarket.rocket.virtualorder.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 화면 표시용 주문번호 {@code yyyyMMdd-NNNNNN}을 만든다. 날짜는 한국 시간(Asia/Seoul) 기준이고,
 * 뒤 6자리는 그날 순번(000001부터)이다. 그날 마지막 번호 + 1을 쓴다.
 *
 * <p>
 * 시퀀스 표를 두지 않고 트랜잭션 범위 advisory lock({@code pg_advisory_xact_lock})으로 같은 날 번호 계산을 줄 세운다.
 * 순번은 저장된 주문에서 계산하므로 롤백된 주문의 번호는 다음 주문이 다시 쓴다.
 */
@Component
public class VirtualOrderNumberGenerator {

	static final ZoneId ORDER_DATE_ZONE = ZoneId.of("Asia/Seoul");

	static final int MAX_DAILY_SEQUENCE = 999_999;

	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.BASIC_ISO_DATE;

	/** pg_advisory_xact_lock(int, int)의 첫 키. 두 번째 키는 날짜(yyyyMMdd 정수)다. */
	private static final String LOCK_NAME = "virtualOrder.orderNo";

	private final NamedParameterJdbcTemplate jdbc;

	VirtualOrderNumberGenerator(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 주문 시각의 한국 날짜로 다음 주문번호를 만든다. 주문을 넣는 트랜잭션 안에서 불러야 한다.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public String next(Instant orderedAt) {
		String date = LocalDate.ofInstant(orderedAt, ORDER_DATE_ZONE).format(DATE_FORMAT);
		String prefix = date + "-";
		// 같은 날 번호를 받는 트랜잭션을 줄 세운다. 잠금은 트랜잭션이 끝날 때 풀리므로, 뒤 트랜잭션은 앞 주문이
		// 저장(또는 롤백)된 뒤에 마지막 번호를 읽는다. 날짜마다 다른 키라 다른 날 주문끼리는 기다리지 않는다.
		this.jdbc.query("select pg_advisory_xact_lock(hashtext(:lockName), :date)",
				new MapSqlParameterSource().addValue("lockName", LOCK_NAME).addValue("date", Integer.parseInt(date)),
				(rs) -> {
				});
		// 모든 번호가 같은 자리 형식이라 문자열 범위로 그날 번호만 고를 수 있고 orderNo UNIQUE 인덱스를 쓴다.
		String last = this.jdbc.queryForObject("""
				select max("orderNo") from "virtualOrder" where "orderNo" between :first and :last""",
				new MapSqlParameterSource().addValue("first", prefix + format(0))
					.addValue("last", prefix + format(MAX_DAILY_SEQUENCE)),
				String.class);
		int sequence = (last != null) ? Integer.parseInt(last.substring(prefix.length())) + 1 : 1;
		if (sequence > MAX_DAILY_SEQUENCE) {
			throw new IllegalStateException("Daily virtual order number exhausted for " + prefix);
		}
		return prefix + format(sequence);
	}

	private static String format(int sequence) {
		return String.format("%06d", sequence);
	}

}
