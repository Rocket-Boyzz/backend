package com.naeilmarket.rocket.worldcup.dto;

import java.math.BigDecimal;

/**
 * 월드컵 랭킹 한 줄(ROC-290). {@code rank}는 정렬한 순번(1~8)이라 우승 수가 같아도 겹치지 않는다. {@code winRate}는 서버가 계산한
 * 퍼센트(소수 첫째 자리)이고 JSON 숫자로 나간다(예: 37.5).
 */
public record WorldCupRankingItem(int rank, WorldCupRankingProduct product, long winCount, BigDecimal winRate) {

}
