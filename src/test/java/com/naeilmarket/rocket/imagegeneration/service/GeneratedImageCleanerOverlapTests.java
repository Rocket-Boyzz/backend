package com.naeilmarket.rocket.imagegeneration.service;

import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import com.naeilmarket.rocket.imagegeneration.ImageGenerationApiTestBase;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-303: 정리 작업과 수정본 저장이 실제로 겹칠 때(두 DB 연결) 파일 없는 이미지를 수정본이 가리키는 일이 없어야 한다. 수정본 저장 트랜잭션이 이미지를
 * 가리키는 행을 넣고 아직 커밋하지 않은 사이 정리 작업이 같은 이미지를 지우려 하면, 정리는 잠금을 기다리다 수정본이 커밋된 뒤 외래 키에 막혀 그
 * 이미지를 건너뛰어야 하고, 저장소 파일은 지워지지 않아야 한다.
 */
@ExtendWith(OutputCaptureExtension.class)
class GeneratedImageCleanerOverlapTests extends ImageGenerationApiTestBase {

	private static final Instant NOW = Instant.parse("2026-11-12T03:00:00Z");

	@Autowired
	private GeneratedImageCleaner cleaner;

	@Autowired
	private DataSource dataSource;

	@Test
	@DisplayName("ROC-303: 수정본 저장이 이미지를 가리키는 행을 넣고 커밋하기 전에 정리가 시작돼도, 커밋 뒤 정리는 그 이미지를 건너뛰고 저장소 파일을 지우지 않는다")
	void cleanupDoesNotDeleteFileOfImageThatABlockedRevisionPointsTo(CapturedOutput output) throws Exception {
		this.clock.fixAt(NOW);
		UUID companyId = insertCompany();
		int leaf = insertCategoryTree("과자-" + UUID.randomUUID(), "g")[2];
		UUID image = insertStoredImage(companyId, "generated", NOW.minus(Duration.ofDays(3)));
		String key = storageKey(image);

		ExecutorService pool = Executors.newSingleThreadExecutor();
		try (Connection saver = this.dataSource.getConnection()) {
			saver.setAutoCommit(false);
			JdbcTemplate tx = new JdbcTemplate(new SingleConnectionDataSource(saver, true));
			UUID draftId = tx.queryForObject(
					"insert into \"productDraft\" (\"companyId\", \"entryPath\") values (?, 'direct') returning id",
					UUID.class, companyId);
			tx.update("""
					insert into "productRevision" ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel",
					"keyFeatures", description, "mainProductImageId", "totalAmount", "amountUnit", "createdAt")
					values (?, 1, '수정본', ?, 3000, '120g', '특징', '설명', ?, 600, 'g', ?)
					""", draftId, leaf, image, Timestamp.from(NOW));

			// 수정본은 아직 커밋 전이라 정리 쪽에서는 보이지 않는다. 정리를 시작해 이미지 행의 잠금을 기다리게 한다.
			Future<Integer> cleaning = pool.submit(this.cleaner::cleanup);
			waitUntilSomeoneWaitsForALock();
			saver.commit();

			assertThat(cleaning.get(30, TimeUnit.SECONDS)).isZero();
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(this.jdbc.queryForObject("select count(*) from \"productRevision\" where \"mainProductImageId\" = ?",
				Integer.class, image))
			.isEqualTo(1);
		assertThat(this.jdbc.queryForObject("select count(*) from \"productImage\" where id = ?", Integer.class, image))
			.isEqualTo(1);
		// 수정본이 가리키는 이미지의 파일은 남아 있어야 한다.
		assertThat(this.storage.files).containsKey(key);
		assertThat(this.storage.deletedKeys).doesNotContain(key);
		assertThat(output.getAll()).doesNotContain(companyId.toString());
	}

	/** 다른 연결이 행 잠금을 기다리는 중이 될 때까지(최대 10초) 기다린다. */
	private void waitUntilSomeoneWaitsForALock() throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (System.nanoTime() < deadline) {
			Integer waiting = this.jdbc.queryForObject(
					"select count(*) from pg_stat_activity where wait_event_type = 'Lock' and datname = current_database()",
					Integer.class);
			if (waiting != null && waiting > 0) {
				return;
			}
			Thread.sleep(50);
		}
		throw new AssertionError("the cleanup never waited for the row lock");
	}

}
