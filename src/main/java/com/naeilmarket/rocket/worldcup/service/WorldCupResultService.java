package com.naeilmarket.rocket.worldcup.service;

import java.util.UUID;

import tools.jackson.databind.JsonNode;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;
import com.naeilmarket.rocket.common.security.Ownership;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;
import com.naeilmarket.rocket.worldcup.dto.WorldCupResultResponse;
import com.naeilmarket.rocket.worldcup.entity.NewWorldCupResult;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultConstraints;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultQuery;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultQuery.Target;
import com.naeilmarket.rocket.worldcup.persistence.WorldCupResultRepository;
import com.naeilmarket.rocket.worldcup.service.WorldCupResultRequest.Validated;

/**
 * 소비자 월드컵 우승 결과 저장(ROC-289, 공통 ADR-070 제안·공통 ADR-026, ADR 2026-11-12-consumer-world-cup-api).
 *
 * <p>
 * 판정 순서(앞에서 걸리면 거기서 끝난다):
 * <ol>
 * <li>역할: 소비자가 아니면 403 {@code CONSUMER_ONLY}(경로 규칙), 토큰 없음 401.</li>
 * <li>소비자 상태: 행이 없으면 401 {@code UNAUTHORIZED}, 탈퇴했으면 403 {@code ACCOUNT_WITHDRAWN}(행동 이벤트와 같다).</li>
 * <li>형식: 틀린 항목을 모두 모아 400 {@code INVALID_INPUT}({@link WorldCupResultRequest}).</li>
 * <li>중복: 같은 {@code id}가 이미 있으면 월드컵·우승 상품·소비자를 보지 않고 내용도 비교하지 않고 202 {@code duplicates}
 * (공통 ADR-026 결정 1). 월드컵이 그 사이 닫혔거나 없어졌어도 재시도가 안전하도록 이 판정이 월드컵 확인보다 먼저다.</li>
 * <li>월드컵: 없으면 404 {@code WORLD_CUP_NOT_FOUND}, 닫혔으면 409 {@code WORLD_CUP_CLOSED}. 월드컵 행을 {@code for share}로 잠그고
 * 읽어 이 트랜잭션이 끝나기 전에는 월드컵이 닫히지 않는다({@link WorldCupResultQuery#lockTarget}).</li>
 * <li>우승 상품: 이 월드컵의 후보가 아니면 400 {@code INVALID_INPUT}(fields {@code winnerProductId}).</li>
 * <li>저장: {@link com.naeilmarket.rocket.worldcup.persistence.WorldCupResultRepository#insertIfAbsent}. 동시에 같은 id가
 * 들어오면 한쪽만 저장되고 다른 쪽은 {@code duplicates}다.</li>
 * </ol>
 *
 * <p>
 * 소비자·연령대·성별은 토큰의 소비자 계정에서 채우고 받은 시각({@code receivedAt})은 DB 기본값이다. 클라이언트가 같은 이름의 값을
 * 보내도 읽지 않는다. 후보 상품이 내려가(hidden) 있어도 월드컵이 열려 있고 후보이면 받는다(상품을 내릴 때 그 월드컵을 닫으므로 보통은 생기지
 * 않는 상태다, {@link WorldCupAutoClose}). {@code behaviorEvent}는 건드리지 않는다(BR-012).
 */
@Service
public class WorldCupResultService {

	private final ConsumerRepository consumers;

	private final WorldCupResultQuery query;

	private final WorldCupResultRepository results;

	WorldCupResultService(ConsumerRepository consumers, WorldCupResultQuery query,
			WorldCupResultRepository results) {
		this.consumers = consumers;
		this.query = query;
		this.results = results;
	}

	/**
	 * @param worldCupId 경로의 월드컵 ID 문자열
	 * @param body 요청 본문 {@code { id, winnerProductId, occurredAt }}(JSON 값 그대로). 없으면 {@code null}
	 */
	@Transactional
	public WorldCupResultResponse submit(AuthenticatedAccount account, String worldCupId, JsonNode body) {
		UUID consumerId = Ownership.requireConsumer(account);
		Consumer consumer = activeConsumer(consumerId);
		Validated request = WorldCupResultRequest.validate(worldCupId, body);

		if (this.query.exists(request.id())) {
			return WorldCupResultResponse.duplicate(request.id());
		}
		Target target = this.query.lockTarget(request.worldCupId(), request.winnerProductId())
			.orElseThrow(() -> new BusinessException(ErrorCode.WORLD_CUP_NOT_FOUND));
		if (!target.open()) {
			throw new BusinessException(ErrorCode.WORLD_CUP_CLOSED);
		}
		if (!target.winnerIsCandidate()) {
			throw notCandidate();
		}

		NewWorldCupResult result = new NewWorldCupResult(request.id(), request.worldCupId(), consumerId,
				request.winnerProductId(), consumer.getAgeGroup(), consumer.getGender(), request.occurredAt());
		try {
			return this.results.insertIfAbsent(result) ? WorldCupResultResponse.saved(request.id())
					: WorldCupResultResponse.duplicate(request.id());
		}
		catch (DataIntegrityViolationException ex) {
			// 우승 상품이 후보인지 확인한 뒤 저장하기까지 사이에 후보가 바뀐 경쟁 상황(복합 외래 키 위반)만 후보 확인에서 걸린 것과 같은
			// 입력 오류로 알린다. 다른 제약(소비자 외래 키·CHECK 등)은 입력 오류가 아니라 서버 문제이므로 다시 던져 500으로 남긴다.
			// 원인 예외의 메시지에는 요청 값이 들어갈 수 있어 응답에 싣지 않는다.
			if (WorldCupResultConstraints.isWinnerNotCandidate(ex)) {
				throw notCandidate();
			}
			throw ex;
		}
	}

	private static BusinessException notCandidate() {
		return WorldCupResultRequest.invalidField("winnerProductId", "이 월드컵의 후보 상품이 아닙니다.");
	}

	/**
	 * accessToken은 만료까지 유효하므로(ADR-008) 탈퇴 뒤에도 남은 토큰으로 들어올 수 있다. 행이 없으면 토큰의 계정을 알 수 없어 401로
	 * 본다(행동 이벤트와 같다).
	 */
	private Consumer activeConsumer(UUID consumerId) {
		Consumer consumer = this.consumers.findById(consumerId)
			.orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
		if (consumer.isWithdrawn()) {
			throw new BusinessException(ErrorCode.ACCOUNT_WITHDRAWN);
		}
		return consumer;
	}

}
