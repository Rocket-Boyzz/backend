package com.naeilmarket.rocket.productdraft.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.naeilmarket.rocket.productdraft.entity.ProductRevision;

/**
 * 수정본 내용(등록 건 상세 {@code latestRevision}, 운영자 심사 상세 {@code revision}).
 *
 * <p>
 * {@code totalAmount}는 JSON 숫자이고 뒤쪽 0과 지수 표기 없이 준다(600.00 → 600, 600.50 → 600.5, ROC-180). V8 전 수정본은
 * {@code totalAmount}·{@code amountUnit} 모두 {@code null}이다.
 */
public record RevisionResponse(UUID id, int revisionNo, String name, Integer categoryId, int price,
		BigDecimal totalAmount, String amountUnit, String unitLabel, String keyFeatures, List<String> keywords,
		String description, UUID mainProductImageId, Instant createdAt) {

	static RevisionResponse from(ProductRevision revision) {
		return new RevisionResponse(revision.getId(), revision.getRevisionNo(), revision.getName(),
				revision.getCategoryId(), revision.getPrice(), plain(revision.getTotalAmount()),
				revision.getAmountUnit(), revision.getUnitLabel(), revision.getKeyFeatures(), revision.getKeywords(),
				revision.getDescription(), revision.getMainProductImageId(), revision.getCreatedAt());
	}

	/**
	 * DB 값(scale 2)의 뒤쪽 0을 뺀다. {@code stripTrailingZeros}만 하면 600.00이 6E+2(scale -2)가 되고 Jackson이 BigDecimal을
	 * {@code toString}으로 써서 지수 표기가 나가므로, scale이 음수면 0으로 되돌린다. scale 0~2의 값은 {@code toString}이 지수 표기를 쓰지
	 * 않는다.
	 */
	static BigDecimal plain(BigDecimal amount) {
		if (amount == null) {
			return null;
		}
		BigDecimal stripped = amount.stripTrailingZeros();
		return (stripped.scale() < 0) ? stripped.setScale(0) : stripped;
	}

}
