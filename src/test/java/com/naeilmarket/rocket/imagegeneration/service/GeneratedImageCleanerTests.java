package com.naeilmarket.rocket.imagegeneration.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;

import com.naeilmarket.rocket.imagegeneration.ImageGenerationApiTestBase;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-303: 1시간마다 도는 정리 작업(ai ADR 2026-11-12 대표 이미지 생성 §5). {@code imageType = generated}이고 24시간이 지났고 어떤
 * {@code productRevision.mainProductImageId}·{@code product.mainProductImageId}도 가리키지 않는 이미지를 저장소 파일을 지운 뒤 행을 지운다. 저장소 삭제가
 * 실패하면 행을 남기고 ERROR 로그를 쓴 뒤 다음 실행 때 다시 시도한다. 업로드·운영 제작 이미지는 대상이 아니다.
 */
@ExtendWith(OutputCaptureExtension.class)
class GeneratedImageCleanerTests extends ImageGenerationApiTestBase {

	private static final Instant NOW = Instant.parse("2026-11-12T03:00:00Z");

	@Autowired
	private GeneratedImageCleaner cleaner;

	@Autowired
	private ApplicationContext context;

	@Test
	@DisplayName("ROC-303: 24시간이 지난 미사용 generated 이미지는 저장소 파일을 지운 뒤 행을 지운다")
	void removesOldUnreferencedGeneratedImages() {
		this.clock.fixAt(NOW);
		UUID companyId = insertCompany();
		UUID image = insertStoredImage(companyId, "generated", NOW.minus(Duration.ofHours(30)));
		String key = storageKey(image);

		assertThat(this.cleaner.cleanup()).isGreaterThanOrEqualTo(1);

		assertThat(this.storage.files).doesNotContainKey(key);
		assertThat(this.storage.deletedKeys).contains(key);
		assertThat(imageRows(image)).isZero();
	}

	@Test
	@DisplayName("ROC-303: 경계는 24시간이다. 24시간이 지난 것(정확히 24시간 포함)만 지우고 그보다 새것은 남긴다")
	void ageBoundaryIsTwentyFourHours() {
		this.clock.fixAt(NOW);
		UUID companyId = insertCompany();
		UUID older = insertStoredImage(companyId, "generated", NOW.minus(Duration.ofHours(24)));
		UUID newer = insertStoredImage(companyId, "generated", NOW.minus(Duration.ofHours(24)).plusSeconds(1));
		UUID fresh = insertStoredImage(companyId, "generated", NOW.minus(Duration.ofHours(1)));

		this.cleaner.cleanup();

		assertThat(imageRows(older)).isZero();
		assertThat(imageRows(newer)).isEqualTo(1);
		assertThat(imageRows(fresh)).isEqualTo(1);
		assertThat(this.storage.files).containsKeys(storageKey(newer), storageKey(fresh));
	}

	@Test
	@DisplayName("ROC-303: 수정본(productRevision)이나 상품(product)이 가리키는 generated 이미지는 24시간이 지나도 지우지 않는다")
	void keepsImagesThatRevisionsOrProductsPointTo() {
		this.clock.fixAt(NOW);
		UUID companyId = insertCompany();
		int leaf = insertCategoryTree("과자-" + UUID.randomUUID(), "g")[2];
		Instant old = NOW.minus(Duration.ofDays(3));
		UUID revisionImage = insertStoredImage(companyId, "generated", old);
		UUID productImage = insertStoredImage(companyId, "generated", old);
		UUID unused = insertStoredImage(companyId, "generated", old);
		UUID draftId = this.jdbc.queryForObject(
				"insert into \"productDraft\" (\"companyId\", \"entryPath\") values (?, 'direct') returning id",
				UUID.class, companyId);
		UUID revisionId = insertRevision(draftId, leaf, revisionImage);
		this.jdbc.update("""
				insert into product ("productType", "categoryId", "companyId", name, price, "unitLabel", description,
				"mainProductImageId", "publishedProductRevisionId", "totalAmount", "amountUnit")
				values ('upcoming', ?, ?, '상품', 3000, '120g', '설명', ?, ?, 600, 'g')
				""", leaf, companyId, productImage, revisionId);

		this.cleaner.cleanup();

		assertThat(imageRows(revisionImage)).isEqualTo(1);
		assertThat(imageRows(productImage)).isEqualTo(1);
		assertThat(this.storage.files).containsKeys(storageKey(revisionImage), storageKey(productImage));
		assertThat(imageRows(unused)).isZero();
		assertThat(this.storage.files).doesNotContainKey("product-images/" + unused + ".webp");
	}

	@Test
	@DisplayName("ROC-303: 업로드·운영 제작 이미지는 오래돼도 정리 대상이 아니다")
	void uploadAndInternalImagesAreNotTargets() {
		this.clock.fixAt(NOW);
		UUID companyId = insertCompany();
		Instant old = NOW.minus(Duration.ofDays(30));
		UUID upload = insertStoredImage(companyId, "upload", old);
		UUID internal = insertStoredImage(null, "internal", old);

		this.cleaner.cleanup();

		assertThat(imageRows(upload)).isEqualTo(1);
		assertThat(imageRows(internal)).isEqualTo(1);
		assertThat(this.storage.files).containsKeys(storageKey(upload), storageKey(internal));
		assertThat(this.storage.deletedKeys).doesNotContain(storageKey(upload), storageKey(internal));
	}

	@Test
	@DisplayName("ROC-303: 저장소 삭제가 실패하면 행을 남기고 ERROR 로그를 쓰며, 다음 실행에서 다시 시도해 지운다. 한 이미지의 실패가 다른 이미지를 막지 않는다")
	void keepsRowWhenStorageDeleteFailsAndRetriesNextRun(CapturedOutput output) {
		this.clock.fixAt(NOW);
		UUID companyId = insertCompany();
		Instant old = NOW.minus(Duration.ofDays(2));
		UUID image = insertStoredImage(companyId, "generated", old);
		String key = storageKey(image);
		this.storage.failDeletes = true;

		this.cleaner.cleanup();

		assertThat(imageRows(image)).isEqualTo(1);
		assertThat(this.storage.files).containsKey(key);
		assertThat(output.getAll()).contains("ERROR").contains(image.toString());
		assertThat(output.getAll().lines().filter((line) -> line.contains(image.toString()))).allSatisfy(
				(line) -> assertThat(line).doesNotContain(companyId.toString()));

		this.storage.failDeletes = false;
		this.cleaner.cleanup();

		assertThat(imageRows(image)).isZero();
		assertThat(this.storage.files).doesNotContainKey(key);
	}

	@Test
	@DisplayName("ROC-303: 정리한 이미지를 가리키던 생성 기록은 남고 productImageId만 NULL이 된다(횟수·입력 지문 기록 유지)")
	void generationRecordSurvivesCleanup() {
		this.clock.fixAt(NOW);
		UUID companyId = insertCompany();
		UUID image = insertStoredImage(companyId, "generated", NOW.minus(Duration.ofDays(2)));
		UUID generation = insertGeneration(companyId, UUID.randomUUID(), "completed", "hash", NOW.minus(Duration.ofDays(2)),
				"job-" + UUID.randomUUID(), image);

		this.cleaner.cleanup();

		assertThat(this.jdbc.queryForMap("select status, \"productImageId\" from \"productImageGeneration\" where id = ?",
				generation))
			.containsEntry("status", "completed")
			.containsEntry("productImageId", null);
	}

	@Test
	@DisplayName("ROC-303: 테스트 컨텍스트에는 정리 스케줄이 없다(rocket.image-generation.cleanup.enabled=false). 정리는 테스트가 직접 부른다")
	void schedulingIsOffInTests() {
		assertThat(this.context.getBeansOfType(GeneratedImageCleanupScheduling.class)).isEmpty();
	}

	@Test
	@DisplayName("ROC-303: 지울 이미지가 없으면 저장소를 부르지 않고 0을 돌려준다")
	void nothingToCleanUp() {
		this.clock.fixAt(NOW);
		UUID companyId = insertCompany();
		insertStoredImage(companyId, "generated", NOW.minus(Duration.ofHours(2)));
		int deletedBefore = this.storage.deletedKeys.size();

		assertThat(this.cleaner.cleanup()).isZero();
		assertThat(this.storage.deletedKeys).hasSize(deletedBefore);
	}

	private int imageRows(UUID imageId) {
		return this.jdbc.queryForObject("select count(*) from \"productImage\" where id = ?", Integer.class, imageId);
	}

	private UUID insertRevision(UUID draftId, int categoryId, UUID imageId) {
		return this.jdbc.queryForObject("""
				insert into "productRevision" ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel",
				"keyFeatures", description, "mainProductImageId", "totalAmount", "amountUnit", "createdAt")
				values (?, 1, '수정본', ?, 3000, '120g', '특징', '설명', ?, 600, 'g', ?) returning id
				""", UUID.class, draftId, categoryId, imageId, Timestamp.from(NOW));
	}

}
