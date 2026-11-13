package com.naeilmarket.rocket.worldcup.dto;

import java.util.List;

/**
 * 월드컵 우승 랭킹 응답(ROC-290, 소비자·기업 공통). {@code completedCount}는 그 월드컵의 우승 결과 행 수(같은 소비자의 반복도 판마다
 * 센다)이고, {@code items}는 후보 8개 모두를 우승 많은 순(같으면 이름 순)으로 담는다.
 */
public record WorldCupRankingResponse(long completedCount, List<WorldCupRankingItem> items) {

}
