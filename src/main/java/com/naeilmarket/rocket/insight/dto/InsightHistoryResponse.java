package com.naeilmarket.rocket.insight.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 인사이트 생성 기록 목록 응답(API 명세서 §11, ROC-230, docs/adr/2026-11-09-insight-history.md). 기업·상품 ID와 결과 내용은 싣지 않는다.
 * @param from 정규화한 기간 시작일(YYYY-MM-DD, KST). 생략하면 운영 기간 시작일이다
 * @param to 정규화한 기간 종료일(YYYY-MM-DD, KST). 생략하면 운영 기간 종료일이다
 * @param items 그 기간과 같은 기간으로 만든 완료 리포트, 최신순. 없으면 빈 배열. 실패한 생성은 저장하지 않아 없다
 * @param canCreateToday 오늘(KST, 접수일 기준) 이 기간으로 만든 리포트가 없으면 {@code true}
 * @param regenerableAt {@code canCreateToday}가 {@code false}일 때만: 새로 만들 수 있는 시각(다음 KST 자정, ISO 8601 UTC). 그 밖에는
 * 키를 뺀다
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record InsightHistoryResponse(String from, String to, List<Item> items, boolean canCreateToday,
		Instant regenerableAt) {

	/**
	 * 리포트 한 건.
	 * @param id 결과 ID. 상세 조회 {@code GET .../insights/{id}}에 쓴다
	 * @param generatedAt 생성 시각(backend가 완료를 처음 본 시각, ISO 8601 UTC). 작업 조회 응답의 {@code generatedAt}과 같다
	 * @param traceId 실행 추적 ID. 모르면 키를 뺀다
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Item(UUID id, Instant generatedAt, String traceId) {

	}

}
