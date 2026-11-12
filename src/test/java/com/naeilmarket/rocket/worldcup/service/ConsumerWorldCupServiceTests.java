package com.naeilmarket.rocket.worldcup.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupCandidate;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupDetail;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupItem;
import com.naeilmarket.rocket.worldcup.persistence.ConsumerWorldCupQuery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ROC-288 소비자 월드컵 상세의 후보 섞기. DB와 HTTP 없이 주입한 {@link Random}으로 순서를 확인한다.
 *
 * <p>
 * TC 시나리오 없음: ROC-288 — 소비자 월드컵 조회. 이 클래스는 .feature가 아직 없는 동안의 단위 테스트다.
 */
class ConsumerWorldCupServiceTests {

	private static final UUID WORLD_CUP_ID = UUID.randomUUID();

	private static final List<ConsumerWorldCupCandidate> CANDIDATES = IntStream.range(0, 8)
		.mapToObj((i) -> new ConsumerWorldCupCandidate(UUID.randomUUID(), "후보" + i, 1000 + i, "100g",
				"/product-images/" + i + ".png"))
		.toList();

	private static final List<UUID> CANDIDATE_IDS = CANDIDATES.stream().map(ConsumerWorldCupCandidate::id).toList();

	private final ConsumerWorldCupQuery query = mock(ConsumerWorldCupQuery.class);

	@Test
	@DisplayName("ROC-288: 후보 순서는 주입한 Random이 정한다: 같은 시드는 같은 순서, 다른 시드는 다른 순서이고 후보 8개는 그대로다")
	void orderFollowsInjectedRandom() {
		when(this.query.findOpen(WORLD_CUP_ID)).thenReturn(Optional.of(item()));
		when(this.query.findCandidates(WORLD_CUP_ID)).thenReturn(CANDIDATES);

		List<UUID> seed1 = orderOf(detailWithSeed(1));
		List<UUID> seed1Again = orderOf(detailWithSeed(1));
		List<UUID> seed2 = orderOf(detailWithSeed(2));

		assertThat(seed1).isEqualTo(seed1Again);
		assertThat(seed1).isNotEqualTo(seed2);
		for (List<UUID> order : List.of(seed1, seed2)) {
			assertThat(order).containsExactlyInAnyOrderElementsOf(CANDIDATE_IDS);
		}
	}

	@Test
	@DisplayName("ROC-288: 첫 경기는 섞은 순서의 앞 두 후보이고, 섞기는 Random으로 후보 목록 전체를 한 번 섞은 것이다")
	void firstTwoOfShuffledOrderPlayFirst() {
		when(this.query.findOpen(WORLD_CUP_ID)).thenReturn(Optional.of(item()));
		when(this.query.findCandidates(WORLD_CUP_ID)).thenReturn(CANDIDATES);
		List<ConsumerWorldCupCandidate> expected = new ArrayList<>(CANDIDATES);
		Collections.shuffle(expected, new Random(7));

		ConsumerWorldCupDetail detail = detailWithSeed(7);

		assertThat(detail.candidates()).containsExactlyElementsOf(expected);
		assertThat(detail.candidates().subList(0, 2)).containsExactlyElementsOf(expected.subList(0, 2));
	}

	@Test
	@DisplayName("ROC-288: 저장소가 준 후보 목록(바꿀 수 없는 목록)을 바꾸지 않고 섞어, 같은 목록을 다시 섞어도 된다")
	void doesNotMutateQueryResult() {
		when(this.query.findOpen(WORLD_CUP_ID)).thenReturn(Optional.of(item()));
		when(this.query.findCandidates(WORLD_CUP_ID)).thenReturn(CANDIDATES);
		ConsumerWorldCupService service = new ConsumerWorldCupService(this.query, new Random());

		Set<List<UUID>> orders = new HashSet<>();
		for (int i = 0; i < 20; i++) {
			orders.add(orderOf(service.detail(WORLD_CUP_ID.toString())));
		}

		assertThat(orders.size()).isGreaterThan(1);
		assertThat(CANDIDATES.get(0).name()).isEqualTo("후보0");
	}

	@Test
	@DisplayName("ROC-288: 없거나 닫힌 월드컵은 후보를 읽지 않고 404 WORLD_CUP_NOT_FOUND")
	void unknownWorldCupDoesNotReadCandidates() {
		when(this.query.findOpen(WORLD_CUP_ID)).thenReturn(Optional.empty());
		ConsumerWorldCupService service = new ConsumerWorldCupService(this.query, new Random());

		assertThatThrownBy(() -> service.detail(WORLD_CUP_ID.toString()))
			.isInstanceOfSatisfying(BusinessException.class,
				(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.WORLD_CUP_NOT_FOUND));
		verify(this.query, never()).findCandidates(any());
	}

	@Test
	@DisplayName("ROC-288: 진행 중 월드컵이 없으면 목록은 빈 배열이고 nextCursor는 null이다")
	void emptyPage() {
		when(this.query.findOpenPage(any(), anyInt())).thenReturn(List.of());

		ConsumerWorldCupService.WorldCupPage page = new ConsumerWorldCupService(this.query, new Random()).list(null,
				null);

		assertThat(page.items()).isEmpty();
		assertThat(page.nextCursor()).isNull();
	}

	private static ConsumerWorldCupItem item() {
		return new ConsumerWorldCupItem(WORLD_CUP_ID, "월드컵", null, 8);
	}

	private ConsumerWorldCupDetail detailWithSeed(long seed) {
		return new ConsumerWorldCupService(this.query, new Random(seed)).detail(WORLD_CUP_ID.toString());
	}

	private static List<UUID> orderOf(ConsumerWorldCupDetail detail) {
		return detail.candidates().stream().map(ConsumerWorldCupCandidate::id).toList();
	}

}
