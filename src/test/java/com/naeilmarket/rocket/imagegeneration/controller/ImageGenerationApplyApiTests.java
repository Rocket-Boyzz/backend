package com.naeilmarket.rocket.imagegeneration.controller;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.imagegeneration.ImageGenerationApiTestBase;
import com.naeilmarket.rocket.imagegeneration.service.GeneratedImageCleaner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-303 완료 기준: "생성 → 적용 → 진열 요청"과 "적용하지 않은 생성 파일이 저장소에 남지 않음". 생성한 이미지의 {@code image.id}를 기존 수정본 저장의
 * {@code mainProductImageId}에 그대로 쓰고(새 적용 API 없음, 기존 소유 검사 통과), 진열 요청·운영자 승인까지 가며, 적용하지 않은 생성 이미지는 24시간 뒤 정리
 * 작업이 저장소에서 지우고 적용한 이미지는 남긴다.
 */
class ImageGenerationApplyApiTests extends ImageGenerationApiTestBase {

	private static final String DRAFTS = "/api/v1/product-drafts";

	private static final String REVIEWS = "/api/v1/operator/product-reviews";

	@Autowired
	private GeneratedImageCleaner cleaner;

	@Test
	@DisplayName("ROC-303: 생성한 이미지를 수정본 저장의 mainProductImageId로 쓰고 진열 요청·운영자 승인까지 간다. 운영자 심사 상세에는 생성 이미지 주소가 보인다")
	void generateThenApplyThenSubmitAndApprove() throws Exception {
		Fixture f = fixture();
		UUID imageId = generateImage(f, body(f));

		UUID draftId = createDraft(f.companyId());
		MvcResult revision = saveRevision(f, draftId, imageId).andExpect(status().isCreated()).andReturn();
		assertThat(JsonPath.<Integer>read(revision.getResponse().getContentAsString(), "$.revisionNo")).isEqualTo(1);
		assertThat(this.jdbc.queryForObject("select \"mainProductImageId\" from \"productRevision\" where "
				+ "\"productDraftId\" = ?", UUID.class, draftId))
			.isEqualTo(imageId);

		MvcResult submitted = this.mvc
			.perform(as(post(DRAFTS + "/" + draftId + "/submit").header(IdempotencyService.HEADER,
					"submit-" + UUID.randomUUID()), f.companyId(), AccountRole.COMPANY))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("pending"))
			.andReturn();
		UUID reviewId = UUID.fromString(JsonPath.read(submitted.getResponse().getContentAsString(), "$.productReviewId"));

		UUID operatorId = this.jdbc.queryForObject(
				"insert into operator (\"loginId\", \"passwordHash\") values (?, 'unused') returning id", UUID.class,
				"op_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
		this.mvc.perform(as(get(REVIEWS + "/" + reviewId), operatorId, AccountRole.OPERATOR))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.mainProductImage.id").value(imageId.toString()))
			.andExpect(jsonPath("$.mainProductImage.mimeType").value("image/webp"))
			.andExpect(jsonPath("$.mainProductImage.url")
				.value("https://cdn.test/media/product-images/" + imageId + ".webp"));
		this.mvc.perform(as(post(REVIEWS + "/" + reviewId + "/approve"), operatorId, AccountRole.OPERATOR))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("approved"));

		assertThat(this.jdbc.queryForObject("select \"mainProductImageId\" from product where \"companyId\" = ?",
				UUID.class, f.companyId()))
			.isEqualTo(imageId);
	}

	@Test
	@DisplayName("ROC-303: 다른 기업이 만든 생성 이미지는 수정본 저장에 쓸 수 없다(400 INVALID_INPUT, fields mainProductImageId)")
	void otherCompanysGeneratedImageIsRejected() throws Exception {
		Fixture f = fixture();
		UUID imageId = generateImage(f, body(f));
		Fixture other = fixture();
		UUID draftId = createDraft(other.companyId());

		MvcResult result = saveRevision(other, draftId, imageId).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
			.andReturn();

		assertThat(JsonPath.<List<String>>read(result.getResponse().getContentAsString(),
				"$.error.details.fields[*].field"))
			.containsExactly("mainProductImageId");
	}

	@Test
	@DisplayName("ROC-303: 적용하지 않은 생성 이미지는 24시간 뒤 정리 작업이 저장소 파일과 행을 지우고, 적용한(수정본이 가리키는) 이미지는 남긴다")
	void unappliedGeneratedFilesAreRemovedFromStorage() throws Exception {
		Fixture f = fixture();
		UUID first = generateImage(f, body(f));
		Map<String, Object> changed = body(f);
		changed.put("keyFeatures", "바뀐 특징");
		UUID second = generateImage(f, changed);
		assertThat(this.storage.files).containsOnlyKeys(storageKey(first), storageKey(second));

		UUID draftId = createDraft(f.companyId());
		saveRevision(f, draftId, second).andExpect(status().isCreated());

		// 24시간이 지나기 전에는 아무것도 지우지 않는다.
		Instant createdAt = this.jdbc.queryForObject("select \"createdAt\" from \"productImage\" where id = ?",
				java.sql.Timestamp.class, first).toInstant();
		this.clock.fixAt(createdAt.plus(Duration.ofHours(23)));
		assertThat(this.cleaner.cleanup()).isZero();
		assertThat(this.storage.files).hasSize(2);

		this.clock.fixAt(createdAt.plus(Duration.ofHours(25)));
		this.cleaner.cleanup();

		assertThat(this.storage.files).containsOnlyKeys(storageKey(second));
		assertThat(this.jdbc.queryForObject("select count(*) from \"productImage\" where id = ?", Integer.class, first))
			.isZero();
		assertThat(this.jdbc.queryForObject("select count(*) from \"productImage\" where id = ?", Integer.class, second))
			.isEqualTo(1);
		// 지운 이미지를 가리키던 생성 기록은 남고 productImageId만 비워진다. 횟수·입력 지문 기록은 그대로다.
		assertThat(this.jdbc.queryForObject("select count(*) from \"productImageGeneration\" where \"companyId\" = ? "
				+ "and status = 'completed'", Integer.class, f.companyId()))
			.isEqualTo(2);
		assertThat(this.jdbc.queryForObject("select count(*) from \"productImageGeneration\" where \"companyId\" = ? "
				+ "and \"productImageId\" is null", Integer.class, f.companyId()))
			.isEqualTo(1);
	}

	// ===== 도우미 =====

	/** 생성 요청 → AI 완료 → 작업 조회로 이미지를 저장하고 image.id를 돌려준다. */
	private UUID generateImage(Fixture f, Map<String, Object> body) throws Exception {
		String jobId = aiAccepts("CREATED");
		generate(f.companyId(), body).andExpect(status().isAccepted());
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + jobId
				+ "\",\"type\":\"image_draft\",\"status\":\"COMPLETED\",\"traceId\":\"run-img-1\",\"result\":{\"style\":\"package\","
				+ "\"promptVersion\":\"package-v2.3\",\"image\":{\"mimeType\":\"image/webp\",\"base64\":\"" + webpBase64()
				+ "\",\"width\":1024,\"height\":1024},\"check\":{\"result\":\"pass\",\"reasons\":[]}}}");
		MvcResult polled = this.mvc.perform(as(get("/api/v1/ai-jobs/" + jobId), f.companyId(), AccountRole.COMPANY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andReturn();
		return UUID.fromString(JsonPath.read(polled.getResponse().getContentAsString(), "$.result.image.id"));
	}

	private UUID createDraft(UUID companyId) {
		return this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath", status) values (?, 'direct', 'draft') returning id
				""", UUID.class, companyId);
	}

	private ResultActions saveRevision(Fixture f, UUID draftId, UUID imageId) throws Exception {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", "테스트 그래놀라바");
		body.put("categoryId", f.leaf());
		body.put("price", 3000);
		body.put("totalAmount", 600);
		body.put("unitLabel", "120g");
		body.put("keyFeatures", "간편 조리 / 닭가슴살 사용 / 매콤한 맛");
		body.put("keywords", List.of("그래놀라", "간식"));
		body.put("description", "기업이 쓴 상품 상세 설명");
		body.put("mainProductImageId", imageId.toString());
		return this.mvc.perform(as(post(DRAFTS + "/" + draftId + "/revisions"), f.companyId(), AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(body)));
	}

}
