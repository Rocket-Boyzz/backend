package com.naeilmarket.rocket.worldcup.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupDetail;
import com.naeilmarket.rocket.worldcup.dto.ConsumerWorldCupListResponse;
import com.naeilmarket.rocket.worldcup.dto.WorldCupRankingResponse;
import com.naeilmarket.rocket.worldcup.service.ConsumerWorldCupService;
import com.naeilmarket.rocket.worldcup.service.ConsumerWorldCupService.WorldCupPage;
import com.naeilmarket.rocket.worldcup.service.WorldCupRankingService;

/**
 * 소비자 상품 월드컵 조회 API(ROC-288, 공통 ADR-070 제안, ADR 2026-11-12-consumer-world-cup-api). 소비자만 부른다(경로 규칙
 * {@code /world-cups/**}, 기업·운영자는 403 {@code CONSUMER_ONLY}).
 *
 * <p>
 * 숫자·ID 파라미터도 문자열로 받는다. 형식 오류(400)를 {@code details.fields}에 모아 알리기 위해서다(장보기 목록과 같다).
 */
@RestController
@RequestMapping("/api/v1/world-cups")
public class ConsumerWorldCupController {

	private final ConsumerWorldCupService service;

	private final WorldCupRankingService rankingService;

	ConsumerWorldCupController(ConsumerWorldCupService service, WorldCupRankingService rankingService) {
		this.service = service;
		this.rankingService = rankingService;
	}

	@GetMapping
	public ConsumerWorldCupListResponse list(@RequestParam(required = false) String cursor,
			@RequestParam(required = false) String size) {
		WorldCupPage page = this.service.list(cursor, size);
		return new ConsumerWorldCupListResponse(page.items(), page.nextCursor());
	}

	@GetMapping("/{worldCupId}")
	public ConsumerWorldCupDetail detail(@PathVariable String worldCupId) {
		return this.service.detail(worldCupId);
	}

	/** 우승 랭킹(ROC-290). 닫힌 월드컵도 볼 수 있다(대진 조회와 다르다). */
	@GetMapping("/{worldCupId}/ranking")
	public WorldCupRankingResponse ranking(@PathVariable String worldCupId) {
		return this.rankingService.forConsumer(worldCupId);
	}

}
