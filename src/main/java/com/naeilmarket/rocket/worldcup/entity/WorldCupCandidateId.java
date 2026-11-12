package com.naeilmarket.rocket.worldcup.entity;

import java.io.Serializable;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * 월드컵 후보 상품의 기본 키 (월드컵, 상품).
 */
@Embeddable
public record WorldCupCandidateId(@Column(name = "worldCupId") UUID worldCupId,
		@Column(name = "productId") UUID productId) implements Serializable {
}
