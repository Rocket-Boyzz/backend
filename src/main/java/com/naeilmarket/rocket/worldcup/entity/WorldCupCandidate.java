package com.naeilmarket.rocket.worldcup.entity;

import java.util.UUID;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 월드컵 후보 상품("worldCupCandidate", ROC-286). 월드컵 하나에 후보 정확히 8개이고, 8개인지는 만드는 서비스가 검사한다.
 * 후보의 순서는 저장하지 않는다(공통 ADR-070). 행은 추가만 하고 고치지 않는다.
 */
@Entity
@Table(name = "worldCupCandidate")
public class WorldCupCandidate {

	@EmbeddedId
	private WorldCupCandidateId id;

	protected WorldCupCandidate() {
	}

	public WorldCupCandidate(UUID worldCupId, UUID productId) {
		this.id = new WorldCupCandidateId(worldCupId, productId);
	}

	public WorldCupCandidateId getId() {
		return this.id;
	}

}
