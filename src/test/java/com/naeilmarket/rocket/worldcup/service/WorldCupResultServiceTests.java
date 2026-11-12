package com.naeilmarket.rocket.worldcup.service;

import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.dao.DataIntegrityViolationException;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.consumer.entity.AgeGroup;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.entity.Gender;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;
import com.naeilmarket.rocket.worldcup.dto.WorldCupResultResponse;
import com.naeilmarket.rocket.worldcup.entity.NewWorldCupResult;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultConstraints;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultQuery;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultQuery.Target;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ROC-289 우승 결과 저장의 경쟁 상황 처리. HTTP·DB로는 만들기 어려운 경우(후보 확인과 저장 사이에 복합 외래 키가 깨지거나 같은 id가 먼저
 * 저장되는 경우)를 저장소를 대신하는 가짜로 확인한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-289 — 우승 결과 저장. 이 클래스는 .feature가 아직 없는 동안의 단위 테스트다.
 */
class WorldCupResultServiceTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final UUID consumerId = UUID.randomUUID();

	private final UUID worldCupId = UUID.randomUUID();

	private final UUID resultId = UUID.randomUUID();

	private final UUID winnerId = UUID.randomUUID();

	private final ConsumerRepository consumers = mock(ConsumerRepository.class);

	private final WorldCupResultQuery query = mock(WorldCupResultQuery.class);

	private final WorldCupResultRepository results = mock(WorldCupResultRepository.class);

	private final WorldCupResultService service = new WorldCupResultService(this.consumers, this.query, this.results);

	private final AuthenticatedAccount account = new AuthenticatedAccount(this.consumerId, AccountRole.CONSUMER);

	@Test
	@DisplayName("ROC-289: 저장 때 복합 외래 키(우승 상품이 후보가 아님)가 깨지면 500이 아니라 400 INVALID_INPUT(fields winnerProductId)")
	void winnerNotCandidateViolationAtInsertIsBadRequest() {
		openWorldCupWithCandidate();
		when(this.results.insertIfAbsent(any())).thenThrow(violation("23503",
				"ERROR: insert or update on table \"worldCupResult\" violates foreign key constraint \""
						+ WorldCupResultConstraints.WINNER_NOT_CANDIDATE + "\""));

		assertThatThrownBy(() -> submit()).isInstanceOfSatisfying(BusinessException.class, (ex) -> {
			assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
			assertThat(ex.getDetails()).containsKey("fields");
			assertThat(ex.getDetails().get("fields").toString()).contains("winnerProductId");
		});
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("otherViolations")
	@DisplayName("ROC-289: 복합 외래 키가 아닌 제약 위반(소비자 외래 키·CHECK·원인 없음)은 입력 오류로 바꾸지 않고 그대로 다시 던진다")
	void otherViolationsAreRethrown(String name, DataIntegrityViolationException violation) {
		openWorldCupWithCandidate();
		when(this.results.insertIfAbsent(any())).thenThrow(violation);

		assertThatThrownBy(() -> submit()).isSameAs(violation);
	}

	static Stream<Arguments> otherViolations() {
		return Stream.of(
				Arguments.of("소비자 외래 키 worldCupResult_consumerId_fkey",
						violation("23503", "ERROR: insert or update on table \"worldCupResult\" violates foreign key "
								+ "constraint \"worldCupResult_consumerId_fkey\"")),
				Arguments.of("CHECK worldCupResult_ageGroup_check",
						violation("23514", "ERROR: new row for relation \"worldCupResult\" violates check "
								+ "constraint \"worldCupResult_ageGroup_check\"")),
				// SQLSTATE가 외래 키 위반이 아니면 메시지에 이름이 있어도 후보 오류로 보지 않는다.
				Arguments.of("같은 이름이어도 SQLSTATE가 다름",
						violation("23514", "constraint \"" + WorldCupResultConstraints.WINNER_NOT_CANDIDATE + "\"")),
				Arguments.of("원인 예외 없음", new DataIntegrityViolationException("fk")),
				Arguments.of("원인이 SQLException이 아님",
						new DataIntegrityViolationException("fk", new IllegalStateException("boom"))));
	}

	private static DataIntegrityViolationException violation(String sqlState, String message) {
		return new DataIntegrityViolationException("could not execute statement", new SQLException(message, sqlState));
	}

	@Test
	@DisplayName("ROC-289: 확인 뒤 저장 때 같은 id를 다른 요청이 먼저 저장했으면 202 duplicates다")
	void insertSkippedBecauseSameIdWasSavedConcurrently() {
		openWorldCupWithCandidate();
		when(this.results.insertIfAbsent(any())).thenReturn(false);

		WorldCupResultResponse response = submit();

		assertThat(response.saved()).isEmpty();
		assertThat(response.duplicates()).containsExactly(this.resultId);
	}

	@Test
	@DisplayName("ROC-289: 저장할 때 토큰의 소비자 id와 소비자 프로필의 연령대·성별을 채운다")
	void fillsServerValuesFromConsumer() {
		openWorldCupWithCandidate();
		when(this.results.insertIfAbsent(any())).thenReturn(true);

		WorldCupResultResponse response = submit();

		assertThat(response.saved()).containsExactly(this.resultId);
		org.mockito.ArgumentCaptor<NewWorldCupResult> captor = org.mockito.ArgumentCaptor
			.forClass(NewWorldCupResult.class);
		verify(this.results).insertIfAbsent(captor.capture());
		NewWorldCupResult saved = captor.getValue();
		assertThat(saved.consumerId()).isEqualTo(this.consumerId);
		assertThat(saved.ageGroup()).isEqualTo(AgeGroup.FORTIES);
		assertThat(saved.gender()).isEqualTo(Gender.FEMALE);
		assertThat(saved.worldCupId()).isEqualTo(this.worldCupId);
		assertThat(saved.winnerProductId()).isEqualTo(this.winnerId);
	}

	@Test
	@DisplayName("ROC-289: 이미 저장된 id면 월드컵·후보를 읽지도 저장하지도 않고 duplicates다")
	void existingIdSkipsEverythingElse() {
		when(this.consumers.findById(this.consumerId)).thenReturn(Optional.of(consumer()));
		when(this.query.exists(this.resultId)).thenReturn(true);

		WorldCupResultResponse response = submit();

		assertThat(response.duplicates()).containsExactly(this.resultId);
		verify(this.query, never()).lockTarget(any(), any());
		verify(this.results, never()).insertIfAbsent(any());
	}

	@Test
	@DisplayName("ROC-289: 닫힌 월드컵이면 저장하지 않고 409 WORLD_CUP_CLOSED")
	void closedWorldCupIsNotSaved() {
		when(this.consumers.findById(this.consumerId)).thenReturn(Optional.of(consumer()));
		when(this.query.lockTarget(this.worldCupId, this.winnerId))
			.thenReturn(Optional.of(new Target("closed", true)));

		assertThatThrownBy(() -> submit()).isInstanceOfSatisfying(BusinessException.class,
				(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.WORLD_CUP_CLOSED));
		verify(this.results, never()).insertIfAbsent(any());
	}

	private void openWorldCupWithCandidate() {
		when(this.consumers.findById(this.consumerId)).thenReturn(Optional.of(consumer()));
		when(this.query.lockTarget(this.worldCupId, this.winnerId))
			.thenReturn(Optional.of(new Target("open", true)));
	}

	private static Consumer consumer() {
		return new Consumer("닉네임", AgeGroup.FORTIES, Gender.FEMALE);
	}

	private WorldCupResultResponse submit() {
		JsonNode body = JSON.valueToTree(Map.of("id", this.resultId.toString(), "winnerProductId",
				this.winnerId.toString(), "occurredAt", "2026-11-12T05:58:10Z"));
		return this.service.submit(this.account, this.worldCupId.toString(), body);
	}

}
