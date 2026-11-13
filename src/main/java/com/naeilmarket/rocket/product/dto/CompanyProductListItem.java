package com.naeilmarket.rocket.product.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * 자사 상품 목록 항목(API 명세서 §7, 공통 ADR-040 §1, ROC-194). 상품 내리기 응답({@link CompanyProductResponse})의 필드에
 * {@code hiddenAt}·{@code categoryPath}·{@code mainImageUrl}을 더한 모양이다. 전체 중량은 싣지 않는다(공통 ADR-041 미정).
 *
 * <p>
 * {@code listedAt}은 처음 진열된 시각(반응 수집 시작일)이고, {@code hiddenAt}은 내린 시각으로 진열 중이면 {@code null}이다.
 * {@code categoryPath}는 대분류 > 중분류 > 소분류 이름을 {@code " > "}로 이은 값이다(상품이 상위 단계에 붙어 있으면 있는 단계까지만).
 * {@code mainImageUrl}은 대표 이미지의 공개 주소({@code rocket.storage.public-base-url} + "/" + storageKey)다.
 * {@code productDraftId}는 이 상품을 만든 등록 건이다.
 */
public record CompanyProductListItem(UUID id, String name, int price, String status, Instant listedAt,
		UUID productDraftId, Instant hiddenAt, String categoryPath, String mainImageUrl) {

}
