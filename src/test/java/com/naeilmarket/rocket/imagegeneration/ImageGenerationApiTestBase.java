package com.naeilmarket.rocket.imagegeneration;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.productimage.TestImages;
import com.naeilmarket.rocket.productimage.service.ImageFormat;
import com.naeilmarket.rocket.support.FakeAiServerApiTestSupport;
import com.naeilmarket.rocket.support.FakeImageStorage;

import tools.jackson.databind.json.JsonMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 대표 이미지 생성(ROC-303) 테스트의 공통 준비. 가짜 AI 서버·PostgreSQL 17(Testcontainers)에 더해 이미지 저장소를 메모리 가짜
 * ({@link FakeImageStorage})로 바꾼다. 이 클래스를 쓰는 테스트는 같은 Spring 테스트 컨텍스트(와 AI 작업 보관소)를 함께 쓴다.
 */
@Import(ImageGenerationApiTestBase.FakeStorageConfig.class)
public abstract class ImageGenerationApiTestBase extends FakeAiServerApiTestSupport {

	protected static final String GENERATIONS = "/api/v1/product-image-generations";

	protected static final String AI_SUBMIT = "/ai/v1/image-drafts";

	protected static final String DRAFTS = "/api/v1/product-drafts";

	protected static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	protected FakeImageStorage storage;

	@BeforeEach
	void resetStorage() {
		this.storage.reset();
	}

	/** 생성 기록 한 행을 직접 넣는다. */
	protected UUID insertGeneration(UUID companyId, UUID groupId, String status, String inputHash, Instant createdAt,
			String aiJobId, UUID productImageId) {
		return this.jdbc.queryForObject("""
				insert into "productImageGeneration"
				("companyId", "generationGroupId", "inputHash", "aiJobId", status, "productImageId", "createdAt", "completedAt")
				values (?, ?, ?, ?, ?, ?, ?, ?) returning id
				""", UUID.class, companyId, groupId, inputHash, aiJobId, status, productImageId,
				Timestamp.from(createdAt), "completed".equals(status) ? Timestamp.from(createdAt.plusSeconds(60)) : null);
	}

	protected UUID insertGeneration(UUID companyId, UUID groupId, String status, String inputHash, Instant createdAt) {
		return insertGeneration(companyId, groupId, status, inputHash, createdAt, "job-" + UUID.randomUUID(), null);
	}

	/** 저장소 파일과 {@code "productImage"} 행을 함께 만든다. */
	protected UUID insertStoredImage(UUID companyId, String imageType, Instant createdAt) {
		UUID id = UUID.randomUUID();
		String key = "product-images/" + id + ".webp";
		this.storage.files.put(key, new byte[] { 1, 2, 3 });
		this.jdbc.update("""
				insert into "productImage" (id, "companyId", "imageType", "storageKey", "mimeType", "byteSize", "createdAt")
				values (?, ?, ?, ?, 'image/webp', 3, ?)
				""", id, companyId, imageType, key, Timestamp.from(createdAt));
		return id;
	}

	protected String storageKey(UUID imageId) {
		return this.jdbc.queryForObject("select \"storageKey\" from \"productImage\" where id = ?", String.class,
				imageId);
	}

	protected ResultActions generate(UUID companyId, Map<String, Object> body) throws Exception {
		return this.mvc.perform(as(post(GENERATIONS), companyId, AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(body)));
	}

	/** AI 서버가 새 jobId로 접수 응답(202)을 주게 한다. */
	protected String aiAccepts(String status) {
		return aiAccepts(status, "ai-image-" + UUID.randomUUID());
	}

	protected String aiAccepts(String status, String aiJobId) {
		this.ai.respond("POST", AI_SUBMIT, 202,
				"{\"jobId\":\"" + aiJobId + "\",\"type\":\"image_draft\",\"status\":\"" + status + "\"}");
		return aiJobId;
	}

	/** 접수한 시도를 완료로 만든다(횟수·입력 지문 검사 준비용, 작업 완료 처리 자체는 다른 테스트가 확인한다). */
	protected void completeInDb(String aiJobId) {
		this.jdbc.update("update \"productImageGeneration\" set status = 'completed', \"completedAt\" = now() "
				+ "where \"aiJobId\" = ?", aiJobId);
	}

	protected Map<String, Object> generationRow(String aiJobId) {
		return this.jdbc.queryForMap("select * from \"productImageGeneration\" where \"aiJobId\" = ?", aiJobId);
	}

	protected int generationCount(UUID companyId) {
		return this.jdbc.queryForObject("select count(*) from \"productImageGeneration\" where \"companyId\" = ?",
				Integer.class, companyId);
	}

	protected Fixture fixture() {
		UUID companyId = insertCompany();
		String leafName = "그래놀라-" + UUID.randomUUID();
		int[] tree = insertCategoryTree(leafName, "g");
		String midCode = this.jdbc.queryForObject("select \"naverCategoryCode\" from category where id = ?",
				String.class, tree[1]);
		return new Fixture(companyId, tree[0], tree[1], tree[2], leafName, midCode, UUID.randomUUID());
	}

	protected static Map<String, Object> body(Fixture f) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("generationGroupId", f.groupId().toString());
		body.put("name", "바삭 그래놀라");
		body.put("categoryId", f.leaf());
		body.put("keyFeatures", "귀리 70%");
		return body;
	}

	protected static List<String> fieldNames(MvcResult result) throws Exception {
		return JsonPath.read(result.getResponse().getContentAsString(), "$.error.details.fields[*].field");
	}

	protected static List<String> fieldReasons(MvcResult result) throws Exception {
		return JsonPath.read(result.getResponse().getContentAsString(), "$.error.details.fields[*].reason");
	}

	protected static String webpBase64() {
		return Base64.getEncoder().encodeToString(TestImages.of(ImageFormat.WEBP));
	}

	public record Fixture(UUID companyId, int top, int mid, int leaf, String leafName, String midNaverCode,
			UUID groupId) {

	}

	/** 생성 요청 → AI 완료 → 작업 조회로 이미지를 저장하고 image.id를 돌려준다. */
	protected UUID generateImage(Fixture f, Map<String, Object> body) throws Exception {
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

	protected UUID createDraft(UUID companyId) {
		return this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath", status) values (?, 'direct', 'draft') returning id
				""", UUID.class, companyId);
	}

	protected ResultActions saveRevision(Fixture f, UUID draftId, UUID imageId) throws Exception {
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

	@TestConfiguration(proxyBeanMethods = false)
	public static class FakeStorageConfig {

		@Bean
		@Primary
		FakeImageStorage fakeImageStorage() {
			return new FakeImageStorage();
		}

	}

}
