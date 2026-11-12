package com.naeilmarket.rocket.imagegeneration.controller;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.imagegeneration.ImageGenerationApiTestBase;
import com.naeilmarket.rocket.productdraft.entity.ProductRevision;
import com.naeilmarket.rocket.productdraft.persistence.ProductRevisionRepository;
import com.naeilmarket.rocket.productimage.entity.ProductImage;
import com.naeilmarket.rocket.productimage.persistence.ProductImageRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-303: DDL 없이 {@link ProductImageRepository}를 감시({@code @MockitoSpyBean})해 실패·경합 경로를 만든다. 이 클래스는 감시 빈 때문에 다른
 * 테스트와 Spring 컨텍스트를 따로 쓴다.
 * <ul>
 * <li>이미지 행 저장(DB)이 실패하면 올린 파일을 지우고(보상 삭제) 작업을 {@code FAILED(UPLOAD_FAILED)}로 보인다.</li>
 * <li>수정본을 저장하는 사이 정리 작업이 그 생성 이미지를 지워 외래 키 위반이 나면 500이 아니라 400 {@code INVALID_INPUT}
 * ({@code mainProductImageId})이다.</li>
 * </ul>
 */
class ImageGenerationFailureInjectionApiTests extends ImageGenerationApiTestBase {

	@MockitoSpyBean
	private ProductImageRepository images;

	@MockitoSpyBean
	private ProductRevisionRepository revisions;

	@Test
	@DisplayName("ROC-303: 이미지 행 저장(DB)이 실패하면 올린 파일을 지우고(보상 삭제) 작업을 FAILED(UPLOAD_FAILED)로, 기록은 failed로 둔다")
	void databaseFailureDeletesUploadedFile() throws Exception {
		Fixture f = fixture();
		String jobId = aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted());
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + jobId
				+ "\",\"type\":\"image_draft\",\"status\":\"COMPLETED\",\"traceId\":\"run-img-1\",\"result\":{\"style\":\"package\","
				+ "\"image\":{\"mimeType\":\"image/webp\",\"base64\":\"" + webpBase64()
				+ "\"},\"check\":{\"result\":\"pass\",\"reasons\":[]}}}");
		doThrow(new DataIntegrityViolationException("simulated insert failure")).when(this.images)
			.saveAndFlush(any(ProductImage.class));

		this.mvc.perform(as(get("/api/v1/ai-jobs/" + jobId), f.companyId(), AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("FAILED"))
			.andExpect(jsonPath("$.error.code").value("UPLOAD_FAILED"));

		assertThat(this.storage.putKeys).hasSize(1);
		assertThat(this.storage.files).isEmpty();
		assertThat(this.storage.deletedKeys).containsExactlyElementsOf(this.storage.putKeys);
		assertThat(generationRow(jobId).get("status")).isEqualTo("failed");
		assertThat(generationRow(jobId).get("productImageId")).isNull();
		assertThat(this.jdbc.queryForObject("select count(*) from \"productImage\" where \"companyId\" = ?",
				Integer.class, f.companyId()))
			.isZero();
	}

	@Test
	@DisplayName("ROC-303: 대표 이미지 외래 키가 아닌 다른 제약 위반은 400으로 바뀌지 않고 그대로 500 INTERNAL_ERROR로 올라간다")
	void otherIntegrityViolationsAreNotTurnedIntoBadRequest() throws Exception {
		Fixture f = fixture();
		UUID imageId = generateImage(f, body(f));
		UUID draftId = createDraft(f.companyId());
		doThrow(new DataIntegrityViolationException("some other constraint")).when(this.revisions)
			.saveAndFlush(any(ProductRevision.class));

		saveRevision(f, draftId, imageId).andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"));

		assertThat(this.jdbc.queryForObject("select count(*) from \"productRevision\" where \"productDraftId\" = ?",
				Integer.class, draftId))
			.isZero();
	}

	@Test
	@DisplayName("ROC-303: 수정본 저장 중 정리 작업이 그 생성 이미지를 지워 외래 키 위반이 나면 500이 아니라 400 INVALID_INPUT(mainProductImageId)이고 수정본은 남지 않는다")
	void imageCleanedUpDuringRevisionSaveIsBadRequest() throws Exception {
		Fixture f = fixture();
		UUID imageId = generateImage(f, body(f));
		UUID draftId = createDraft(f.companyId());
		// 소유 확인(findById)을 통과한 직후 정리 작업이 이미지를 지운 것처럼 행을 지운다.
		AtomicBoolean deleted = new AtomicBoolean();
		// 감시 대상이 인터페이스 프록시라 실제 메서드를 부를 수 없어, 지우기 전의 행과 같은 값을 돌려준다.
		ProductImage before = ProductImage.generated(imageId, f.companyId(), "product-images/" + imageId + ".webp",
				"image/webp", 3);
		doAnswer((invocation) -> {
			if (deleted.compareAndSet(false, true)) {
				this.jdbc.update("delete from \"productImage\" where id = ?", imageId);
			}
			return Optional.of(before);
		}).when(this.images).findById(eq(imageId));

		MvcResult result = saveRevision(f, draftId, imageId).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andReturn();

		assertThat(deleted).isTrue();
		assertThat(JsonPath.<java.util.List<String>>read(result.getResponse().getContentAsString(),
				"$.error.details.fields[*].field"))
			.containsExactly("mainProductImageId");
		assertThat(this.jdbc.queryForObject("select count(*) from \"productRevision\" where \"productDraftId\" = ?",
				Integer.class, draftId))
			.isZero();
	}

}
