package com.naeilmarket.rocket.worldcup.service;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import com.naeilmarket.rocket.worldcup.persistence.ConsumerWorldCupQuery;
import com.naeilmarket.rocket.worldcup.persistence.ConsumerWorldCupQuery.ResultTarget;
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

	private final ConsumerWorldCupQuery query = mock(ConsumerWorldCupQuery.class);

	private final WorldCupResultRepository results = mock(WorldCupResultRepository.class);

	private final WorldCupResultService service = new WorldCupResultService(this.consumers, this.query, this.results);

	private final AuthenticatedAccount account = new AuthenticatedAccount(this.consumerId, AccountRole.CONSUMER);

	@Test
	@DisplayName("ROC-289: 후보 확인 뒤 저장 때 복합 외래 키가 깨지면(경쟁 상황) 500이 아니라 400 INVALID_INPUT(fields winnerProductId)")
	void integrityViolationAtInsertIsBadRequest() {
		openWorldCupWithCandidate();
		when(this.results.insertIfAbsent(any())).thenThrow(new DataIntegrityViolationException("fk"));

		assertThatThrownBy(() -> submit()).isInstanceOfSatisfying(BusinessException.class, (ex) -> {
			assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
			assertThat(ex.getDetails()).containsKey("fields");
			assertThat(ex.getDetails().get("fields").toString()).contains("winnerProductId");
		});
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
		when(this.query.resultExists(this.resultId)).thenReturn(true);

		WorldCupResultResponse response = submit();

		assertThat(response.duplicates()).containsExactly(this.resultId);
		verify(this.query, never()).findResultTarget(any(), any());
		verify(this.results, never()).insertIfAbsent(any());
	}

	@Test
	@DisplayName("ROC-289: 닫힌 월드컵이면 저장하지 않고 409 WORLD_CUP_CLOSED")
	void closedWorldCupIsNotSaved() {
		when(this.consumers.findById(this.consumerId)).thenReturn(Optional.of(consumer()));
		when(this.query.findResultTarget(this.worldCupId, this.winnerId))
			.thenReturn(Optional.of(new ResultTarget("closed", true)));

		assertThatThrownBy(() -> submit()).isInstanceOfSatisfying(BusinessException.class,
				(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.WORLD_CUP_CLOSED));
		verify(this.results, never()).insertIfAbsent(any());
	}

	private void openWorldCupWithCandidate() {
		when(this.consumers.findById(this.consumerId)).thenReturn(Optional.of(consumer()));
		when(this.query.findResultTarget(this.worldCupId, this.winnerId))
			.thenReturn(Optional.of(new ResultTarget("open", true)));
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
