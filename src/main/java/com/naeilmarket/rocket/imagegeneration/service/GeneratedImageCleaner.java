package com.naeilmarket.rocket.imagegeneration.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.naeilmarket.rocket.imagegeneration.config.ImageGenerationProperties;
import com.naeilmarket.rocket.imagegeneration.persistence.GeneratedImageQuery;
import com.naeilmarket.rocket.productimage.storage.ImageStorage;

/**
 * 적용하지 않은 생성 이미지 정리(ROC-303, ai ADR 2026-11-12 대표 이미지 생성 §5). {@link GeneratedImageCleanupScheduling}이 1시간마다 부른다.
 *
 * <ul>
 * <li>대상: {@code imageType = generated}, 만든 지 24시간({@code rocket.image-generation.cleanup.min-age}) 이상, 어떤 수정본·상품의
 * {@code mainProductImageId}도 가리키지 않음({@link GeneratedImageQuery}). 업로드·운영 제작 이미지는 대상이 아니다.</li>
 * <li>순서: 저장소 파일을 지운 뒤 행을 지운다. 이미지마다 짧은 트랜잭션을 열어 행을 {@code for update}로 잠근 채 지워, 그 사이 다른 곳이 이 이미지를
 * 가리키게 되는 일을 막는다(막지 않으면 파일만 없어지고 행이 남는 이미지가 생긴다). 잠금을 잡은 채 저장소 삭제(S3 호출 상한 30초)를 기다린다. 한 시간에
 * 한 번 도는 작업이라 감수한다.</li>
 * <li>저장소 삭제가 실패하면 그 이미지의 행을 남기고(트랜잭션을 되돌린다) ERROR 로그를 남긴 뒤 다음 이미지로 넘어간다. 다음 실행이 다시 시도한다. 한 이미지의
 * 실패가 다른 이미지를 막지 않는다.</li>
 * <li>한 번에 {@value #BATCH_LIMIT}개까지만 본다(오래된 순). 남은 것은 다음 실행이 맡는다.</li>
 * <li>로그에는 이미지 ID만 남긴다(기업 ID·파일 내용 없음).</li>
 * </ul>
 */
@Component
public class GeneratedImageCleaner {

	/** 한 번의 실행이 보는 최대 이미지 수. */
	static final int BATCH_LIMIT = 500;

	private static final Logger logger = LoggerFactory.getLogger(GeneratedImageCleaner.class);

	private final GeneratedImageQuery query;

	private final ImageStorage storage;

	private final TransactionTemplate transaction;

	private final ImageGenerationProperties properties;

	private final Clock clock;

	public GeneratedImageCleaner(GeneratedImageQuery query, ImageStorage storage,
			PlatformTransactionManager transactionManager, ImageGenerationProperties properties, Clock clock) {
		this.query = query;
		this.storage = storage;
		this.transaction = new TransactionTemplate(transactionManager);
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * 정리 대상 이미지를 지운다.
	 * @return 지운 이미지 수(저장소 파일과 행을 모두 지운 것)
	 */
	public int cleanup() {
		Instant cutoff = this.clock.instant().minus(this.properties.cleanup().minAge());
		List<UUID> targets = this.query.findTargetIds(cutoff, BATCH_LIMIT);
		int removed = 0;
		for (UUID imageId : targets) {
			try {
				if (removeOne(imageId, cutoff)) {
					removed++;
				}
			}
			catch (RuntimeException ex) {
				// 행을 남기고(트랜잭션이 되돌려진다) 다음 실행에서 다시 시도한다.
				logger.error("Failed to delete a generated product image; keeping the row to retry on the next run: imageId={}",
						imageId, ex);
			}
		}
		if (removed > 0) {
			logger.info("GENERATED_IMAGE_CLEANUP removed={} candidates={}", removed, targets.size());
		}
		return removed;
	}

	private boolean removeOne(UUID imageId, Instant cutoff) {
		return Boolean.TRUE.equals(this.transaction.execute((status) -> {
			Optional<String> storageKey = this.query.lockTarget(imageId, cutoff);
			if (storageKey.isEmpty()) {
				// 후보를 고른 뒤 수정본·상품이 가리키게 됐거나 다른 실행이 먼저 지웠다.
				return false;
			}
			this.storage.delete(storageKey.get());
			this.query.deleteImage(imageId);
			return true;
		}));
	}

}
