package com.naeilmarket.rocket.worldcup.dto;

import java.util.List;
import java.util.UUID;

/**
 * 소비자 월드컵 목록의 항목(ROC-288, ROC-323). 월드컵 필드({@link ConsumerWorldCupItem})에 대표 상품 {@code coverProducts}를
 * 더한 것이다. 대진 조회 응답은 이 필드를 갖지 않는다.
 *
 * <p>
 * {@code coverProducts}는 그 월드컵의 후보 중 월드컵 id로 계산해 고정한 2개이고 배열 순서도 고정이다(왼쪽·오른쪽이 매번 같다).
 * 후보가 2개 미만이면 있는 만큼, 없으면 빈 배열이다(정상 데이터는 항상 8개).
 */
public record ConsumerWorldCupListItem(UUID id, String title, String description, int roundSize,
		List<WorldCupCoverProduct> coverProducts) {

	public static ConsumerWorldCupListItem of(ConsumerWorldCupItem item, List<WorldCupCoverProduct> coverProducts) {
		return new ConsumerWorldCupListItem(item.id(), item.title(), item.description(), item.roundSize(),
				coverProducts);
	}

}
