package com.naeilmarket.rocket.imagegeneration.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 적용하지 않은 생성 이미지 정리 대상의 조회·삭제(ROC-303, ai ADR 2026-11-12 대표 이미지 생성 §5).
 *
 * <p>
 * 대상 = {@code imageType = 'generated'} 이고 {@code createdAt}이 기준 시각 이전(같은 시각 포함)이며, 어떤
 * {@code "productRevision"."mainProductImageId"}·{@code product."mainProductImageId"}도 가리키지 않는 이미지. 두 표 외에
 * {@code "productImage"}를 가리키는 곳은 {@code "productImageGeneration"}뿐이고 그쪽은 {@code on delete set null}이라 막지 않는다(스키마의
 * 외래 키로 확인: V1 {@code product}·{@code productRevision}, V16 생성 기록).
 */
@Component
public class GeneratedImageQuery {

	/** 대상 조건. 후보 조회와 삭제 직전 확인이 같은 조건을 쓴다. */
	private static final String TARGET = "i.\"imageType\" = 'generated' and i.\"createdAt\" <= ? "
			+ "and not exists (select 1 from \"productRevision\" r where r.\"mainProductImageId\" = i.id) "
			+ "and not exists (select 1 from product p where p.\"mainProductImageId\" = i.id)";

	private final JdbcTemplate jdbc;

	public GeneratedImageQuery(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** 정리 대상 이미지 ID(오래된 순). */
	public List<UUID> findTargetIds(Instant createdAtOrBefore, int limit) {
		return this.jdbc.queryForList("select i.id from \"productImage\" i where " + TARGET
				+ " order by i.\"createdAt\", i.id limit ?", UUID.class, utc(createdAtOrBefore), limit);
	}

	/**
	 * 이 이미지가 지금도 정리 대상이면 <b>행을 지우고</b> 저장소 경로를 돌려준다(반드시 트랜잭션 안에서 부른다). 대상 조건(수정본·상품이
	 * 가리키지 않음)을 지우는 문장 안에서 다시 평가하므로 후보를 고른 뒤에 생긴 참조를 새 스냅샷으로 본다.
	 *
	 * <p>
	 * 행을 먼저 지우고 저장소 파일은 그 뒤에 지운다(호출하는 쪽). 아직 커밋하지 않은 수정본 저장이 이 이미지를 가리키려고 행 잠금을 잡고 있으면 이
	 * 문장은 그 트랜잭션이 끝날 때까지 기다린다. 그 수정본이 커밋되면 이 삭제가 외래 키 위반({@code DataIntegrityViolationException})으로
	 * 실패하고, 호출하는 쪽이 트랜잭션을 되돌려 이미지를 남긴다. 외래 키가 마지막 방어선이라 파일만 지워지고 수정본이 그 이미지를 가리키는 일이
	 * 없다. ({@code select … for update}로 먼저 잠그면 기다리는 동안 {@code not exists}를 다시 평가하지 않아 대상으로 잡힌 채 파일이 지워진다.)
	 * @return 지운 행의 저장소 경로. 대상이 아니거나 이미 없으면 비어 있다
	 */
	public Optional<String> deleteIfTarget(UUID imageId, Instant createdAtOrBefore) {
		return this.jdbc
			.queryForList("delete from \"productImage\" i where i.id = ? and " + TARGET + " returning i.\"storageKey\"",
					String.class, imageId, utc(createdAtOrBefore))
			.stream()
			.findFirst();
	}

	/** timestamptz 정밀도(마이크로초)로 자른 UTC 시각. */
	private static OffsetDateTime utc(Instant instant) {
		return OffsetDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
	}

}
