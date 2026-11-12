package com.naeilmarket.rocket.worldcup.persistence;

import java.sql.SQLException;

import org.springframework.dao.DataIntegrityViolationException;

/**
 * {@link WorldCupResultRepository#insertIfAbsent}가 던지는 제약 위반 예외에서 어떤 제약을 어겼는지 가린다(ROC-289). 저장소가
 * JdbcTemplate이라 Hibernate 예외가 없어 {@code UniqueConstraints}를 쓸 수 없다.
 *
 * <p>
 * PostgreSQL은 제약 이름을 오류 메시지({@code ... violates foreign key constraint "이름"})에 큰따옴표로 넣는다. 드라이버
 * 클래스에 기대지 않으려고(런타임 의존성이다) 원인 사슬의 {@link SQLException}에서 SQLSTATE(외래 키 위반 23503)와 메시지의
 * 따옴표 친 제약 이름을 본다. 메시지에는 요청 값이 들어갈 수 있어 여기서는 비교만 하고 어디에도 남기지 않는다.
 */
public final class WorldCupResultConstraints {

	/** V13의 복합 외래 키: (worldCupId, winnerProductId) → worldCupCandidate. 우승 상품이 그 월드컵의 후보가 아니면 어긴다. */
	public static final String WINNER_NOT_CANDIDATE = "worldCupResult_worldCupId_winnerProductId_fkey";

	private static final String FOREIGN_KEY_VIOLATION = "23503";

	private WorldCupResultConstraints() {
	}

	/**
	 * 예외가 우승 상품이 후보가 아니라서 난 복합 외래 키 위반({@value #WINNER_NOT_CANDIDATE})이면 {@code true}. 소비자 외래 키
	 * 위반·CHECK 위반 등 다른 제약은 {@code false}라 부르는 쪽이 다시 던져 서버 오류로 남긴다.
	 */
	public static boolean isWinnerNotCandidate(DataIntegrityViolationException ex) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
			if (cause instanceof SQLException sql && FOREIGN_KEY_VIOLATION.equals(sql.getSQLState())
					&& sql.getMessage() != null && sql.getMessage().contains("\"" + WINNER_NOT_CANDIDATE + "\"")) {
				return true;
			}
		}
		return false;
	}

}
