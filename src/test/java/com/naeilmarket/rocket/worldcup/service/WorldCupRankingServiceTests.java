package com.naeilmarket.rocket.worldcup.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-290 우승 비율 계산(공통 ADR-070 결정 12). TC 시나리오 없음: ROC-290 — 월드컵 우승 랭킹.
 */
class WorldCupRankingServiceTests {

	@ParameterizedTest(name = "[{index}] {0}/{1} = {2}")
	@CsvSource({ "1, 3, 33.3", "2, 3, 66.7", "1, 8, 12.5", "3, 8, 37.5", "1, 6, 16.7", "5, 6, 83.3", "1, 1, 100.0",
			"0, 5, 0.0", "7, 8, 87.5", "1, 16, 6.3", "1, 200, 0.5" })
	@DisplayName("ROC-290: winRate는 winCount ÷ completedCount × 100을 소수 첫째 자리까지 HALF_UP으로 한 번 반올림한다")
	void winRateRoundsHalfUpToOneDecimal(long winCount, long completedCount, String expected) {
		assertThat(WorldCupRankingService.winRate(winCount, completedCount)).isEqualTo(new BigDecimal(expected));
	}

	@Test
	@DisplayName("ROC-290: completedCount가 0이면 0으로 나누지 않고 0.0이다")
	void zeroCompletedCountIsZeroPointZero() {
		BigDecimal rate = WorldCupRankingService.winRate(0, 0);

		assertThat(rate).isEqualTo(new BigDecimal("0.0"));
		assertThat(rate.scale()).isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-290: 소수 자리는 항상 한 자리라 JSON에 100.0·0.0으로 나간다")
	void scaleIsAlwaysOne() {
		assertThat(WorldCupRankingService.winRate(4, 4).toString()).isEqualTo("100.0");
		assertThat(WorldCupRankingService.winRate(0, 4).toString()).isEqualTo("0.0");
	}

}
