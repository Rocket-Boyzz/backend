package com.naeilmarket.rocket.category.persistence;

import java.util.List;
import java.util.UUID;

/**
 * 카테고리 가격 통계의 계산 결과. 지금 표본으로 계산한 값과 저장된 행의 값을 이 형태로 맞춰 비교한다({@code equals}). 가격은 모두
 * 100g(ml)당 원 단위 정수이고 insufficient이면 {@code null}이다.
 * @param refLowPrice 25% 분위수(응답 {@code p25Price})
 * @param refHighPrice 75% 분위수(응답 {@code p75Price})
 * @param avgPrice 평균. 참고용으로 저장만 하고 응답에 넣지 않는다(ai 문서 3절)
 * @param sampleProductIds 표본 상품 ID. PostgreSQL uuid 순서로 정렬돼 있다
 */
public record CategoryPriceStatValues(String status, int sampleCount, Integer medianPrice, Integer refLowPrice,
		Integer refHighPrice, Integer avgPrice, List<UUID> sampleProductIds) {

	public CategoryPriceStatValues {
		sampleProductIds = List.copyOf(sampleProductIds);
	}

}
