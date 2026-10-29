package com.naeilmarket.rocket.contentcheck.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

import com.naeilmarket.rocket.contentcheck.dto.ContentHit;

/**
 * 금지어 매칭 규칙(ADR 2026-10-29-content-check)을 확인한다. DB·Spring 없이 돈다.
 */
class BannedTermMatcherTests {

	private static BannedTermMatcher matcher(String... lines) {
		return BannedTermMatcher.fromLines(List.of(lines));
	}

	@Test
	@DisplayName("금지어가 들어 있으면 원문 위치(start·end)와 원문에서 잘라 낸 text, 필드 이름으로 걸린다")
	void findsTermWithPosition() {
		List<ContentHit> hits = matcher("신라면").find("description", "OO 신라면 맛");

		assertThat(hits).containsExactly(new ContentHit("신라면", "description", 3, 6));
	}

	@Test
	@DisplayName("명세 예시처럼 문자열 맨 앞의 4글자 표현은 start 0, end 4다")
	void positionsAreUtf16Indexes() {
		assertThat(matcher("OO라면").find("description", "OO라면 같은 맛"))
			.containsExactly(new ContentHit("OO라면", "description", 0, 4));
	}

	@Test
	@DisplayName("대소문자를 가리지 않고, text는 원문 표기 그대로다")
	void ignoresCase() {
		assertThat(matcher("Starbucks").find("name", "STARBUCKS 스타일 라떼"))
			.containsExactly(new ContentHit("STARBUCKS", "name", 0, 9));
		assertThat(matcher("STARBUCKS").find("name", "starbucks 라떼"))
			.containsExactly(new ContentHit("starbucks", "name", 0, 9));
	}

	@Test
	@DisplayName("문자열 안의 공백·탭을 무시한다: '신 라 면'도 '신라면'에 걸리고 text는 사이 공백을 포함한 원문이다")
	void ignoresWhitespaceInside() {
		assertThat(matcher("신라면").find("name", "진짜 신 라\t면 맛"))
			.containsExactly(new ContentHit("신 라\t면", "name", 3, 8));
		// 목록 쪽 공백도 무시한다.
		assertThat(matcher("신 라면").find("name", "신라면")).containsExactly(new ContentHit("신라면", "name", 0, 3));
	}

	@Test
	@DisplayName("공백을 건너뛴 일치는 띄어 쓴 덩어리(토큰)를 통째로 덮을 때만 걸린다: '신 라 면 맛'은 걸리고 다른 낱말에 걸친 일치는 안 걸린다")
	void spacedMatchMustCoverWholeTokens() {
		assertThat(matcher("신라면").find("name", "신 라 면 맛")).containsExactly(new ContentHit("신 라 면", "name", 0, 5));
		assertThat(matcher("신라면").find("name", "맛있는 신라 면")).containsExactly(new ContentHit("신라 면", "name", 4, 8));
		assertThat(matcher("청정원").find("name", "청정 원료")).isEmpty();
		assertThat(matcher("삼양").find("name", "홍삼 양갱")).isEmpty();
		assertThat(matcher("사조").find("name", "식사 조리")).isEmpty();
		assertThat(matcher("진라면").find("name", "구워진 라면")).isEmpty();
		assertThat(matcher("오리온").find("name", "훈제오리 온가족")).isEmpty();
	}

	@Test
	@DisplayName("공백 없이 붙은 일치는 낱말 중간이어도 걸린다(기존 부분 일치)")
	void unspacedMatchIsSubstring() {
		assertThat(matcher("청정원").find("name", "청정원료")).containsExactly(new ContentHit("청정원", "name", 0, 3));
		assertThat(matcher("신라면").find("name", "신라면을")).containsExactly(new ContentHit("신라면", "name", 0, 3));
	}

	@Test
	@DisplayName("여러 금지어·여러 번 나오면 모두 start 순으로 걸린다")
	void findsMultipleHitsInOrder() {
		List<ContentHit> hits = matcher("농심", "신라면").find("companyDescription", "신라면과 농심 그리고 또 신라면");

		assertThat(hits).containsExactly(new ContentHit("신라면", "companyDescription", 0, 3),
				new ContentHit("농심", "companyDescription", 5, 7),
				new ContentHit("신라면", "companyDescription", 14, 17));
	}

	@Test
	@DisplayName("영문·숫자 3자 이하 금지어(CJ)는 앞뒤가 영문·숫자가 아닐 때만 걸린다: 'CJ 제일'·'CJ제일'은 걸리고 'CJK'·'ABCJ'는 안 걸린다")
	void shortAlphanumericTermNeedsWordBoundary() {
		BannedTermMatcher cj = matcher("CJ");

		assertThat(cj.find("name", "CJ 제일")).containsExactly(new ContentHit("CJ", "name", 0, 2));
		assertThat(cj.find("name", "CJ제일")).containsExactly(new ContentHit("CJ", "name", 0, 2));
		assertThat(cj.find("name", "맛있는 cj")).containsExactly(new ContentHit("cj", "name", 4, 6));
		assertThat(cj.find("name", "(CJ)")).containsExactly(new ContentHit("CJ", "name", 1, 3));
		assertThat(cj.find("name", "CJK 폰트")).isEmpty();
		assertThat(cj.find("name", "ABCJ")).isEmpty();
		assertThat(cj.find("name", "CJ1")).isEmpty();
	}

	@Test
	@DisplayName("4자 이상이거나 한글이 섞인 금지어는 단어 경계 없이 부분 일치로 걸린다")
	void longOrNonAsciiTermsMatchAnywhere() {
		assertThat(matcher("PEPSI").find("name", "XPEPSIX")).containsExactly(new ContentHit("PEPSI", "name", 1, 6));
		assertThat(matcher("동원F&B").find("name", "A동원F&B")).containsExactly(new ContentHit("동원F&B", "name", 1, 6));
	}

	@Test
	@DisplayName("같은 위치의 중복 hit는 하나만 남는다(목록에 같은 금지어가 대소문자·공백만 다르게 여러 번 있어도)")
	void removesDuplicateHits() {
		BannedTermMatcher duplicated = matcher("신라면", "신 라면", "신라면", "CJ", "cj");

		assertThat(duplicated.terms()).containsExactly("신라면", "cj");
		assertThat(duplicated.find("name", "신라면 CJ")).containsExactly(new ContentHit("신라면", "name", 0, 3),
				new ContentHit("CJ", "name", 4, 6));
	}

	@Test
	@DisplayName("겹치는 다른 금지어는 각자 걸린다")
	void overlappingTermsAreKept() {
		assertThat(matcher("진라면", "라면").find("name", "진라면"))
			.containsExactly(new ContentHit("진라면", "name", 0, 3), new ContentHit("라면", "name", 1, 3));
	}

	@Test
	@DisplayName("금지어 목록이 비어 있으면 무엇이든 걸리지 않는다")
	void emptyListPassesEverything() {
		BannedTermMatcher empty = matcher();

		assertThat(empty.isEmpty()).isTrue();
		assertThat(empty.find("name", "신라면 농심 CJ")).isEmpty();
	}

	@Test
	@DisplayName("'#'으로 시작하는 줄은 주석, 빈 줄·공백 줄은 무시하고 BOM·앞뒤 공백을 뺀다")
	void skipsCommentsAndBlankLines() {
		BannedTermMatcher parsed = matcher("﻿# 예시 목록", "", "   ", "  # 들여쓴 주석", "  농심  ", "\t오뚜기");

		assertThat(parsed.terms()).containsExactly("농심", "오뚜기");
		assertThat(parsed.find("name", "예시 목록")).isEmpty();
	}

	@Test
	@DisplayName("null·빈 문자열은 걸리지 않는다")
	void nullOrEmptyText() {
		assertThat(matcher("농심").find("description", null)).isEmpty();
		assertThat(matcher("농심").find("description", "")).isEmpty();
	}

	@Test
	@DisplayName("기본 예시 목록 파일은 팀 검토 안내 주석으로 시작하고 브랜드명을 읽으며, 일반 명사와 겹치는 이름은 좁혀 둔다")
	void defaultListFileParses() throws IOException {
		List<String> lines;
		try (InputStream in = getClass().getResourceAsStream("/content-check/banned-terms.txt")) {
			assertThat(in).isNotNull();
			lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
		}
		assertThat(lines.get(0)).startsWith("# 예시 목록. S-10 확정 전 팀 검토 필요");

		BannedTermMatcher defaults = BannedTermMatcher.fromLines(lines);
		assertThat(defaults.terms()).contains("농심", "신라면", "cj", "오뚜기", "남양유업", "동원참치")
			.doesNotContain("대상", "남양", "동원", "팔도", "백설", "비비고", "빙그레", "해태", "불닭", "종가집");
		assertThat(defaults.find("description", "남양주 농가의 백설기, 전국 팔도 재료 총동원 대상 고객")).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "잘 비비고 드세요", "빙그레 웃게", "청정 원료", "홍삼 양갱", "식사 조리", "구워진 라면", "해태(김)",
			"불닭 소스", "종가집 손맛", "훈제오리 온가족" })
	@DisplayName("일반 문구 오탐 회귀: 기본 예시 목록으로 검사하면 걸리지 않는다")
	void defaultListHasNoFalsePositive(String text) throws IOException {
		assertThat(defaultMatcher().find("description", text)).isEmpty();
	}

	private BannedTermMatcher defaultMatcher() throws IOException {
		try (InputStream in = getClass().getResourceAsStream("/content-check/banned-terms.txt")) {
			assertThat(in).isNotNull();
			return BannedTermMatcher.fromLines(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList());
		}
	}

}
