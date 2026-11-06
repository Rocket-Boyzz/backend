package com.naeilmarket.rocket.productimage.controller;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;
import com.naeilmarket.rocket.common.web.RequestIdFilter;
import com.naeilmarket.rocket.productimage.TestImages;
import com.naeilmarket.rocket.productimage.service.ImageFormat;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 대표 이미지 업로드 API(API 명세서 §6 {@code POST /product-images}, ADR-020)를 PostgreSQL 17(Testcontainers)까지 거쳐
 * 확인한다. 저장소는 메모리 가짜({@link InMemoryImageStorage})로 바꾼다. multipart 한도 초과는 MockMvc가 흉내 내지 못해
 * 실제 Tomcat(임의 포트)으로 보낸다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, ProductImageApiTests.FakeStorageConfig.class })
class ProductImageApiTests {

	private static final String IMAGES = "/api/v1/product-images";

	private static final String ISO_UTC = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";

	private static final int MAX_BYTES = 5 * 1024 * 1024;

	private static final List<String> ALLOWED_TYPES = List.of("image/jpeg", "image/png", "image/webp");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Autowired
	private InMemoryImageStorage storage;

	@Value("${local.server.port}")
	private int port;

	@BeforeEach
	void resetStorage() {
		this.storage.reset();
	}

	// ===== 저장 =====

	@ParameterizedTest(name = "{0}")
	@EnumSource(ImageFormat.class)
	@DisplayName("JPEG·PNG·WebP는 201 { id, imageType: upload, mimeType, byteSize, url, createdAt }이고 저장소와 DB에 저장된다")
	void storesAllowedFormats(ImageFormat format) throws Exception {
		UUID companyId = insertCompany();
		byte[] content = TestImages.of(format);

		MvcResult result = this.mvc
			.perform(as(multipart(IMAGES).file(filePart("photo." + format.extension(), format.mimeType(), content)),
					companyId, AccountRole.COMPANY))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.length()").value(6))
			.andExpect(jsonPath("$.imageType").value("upload"))
			.andExpect(jsonPath("$.mimeType").value(format.mimeType()))
			.andExpect(jsonPath("$.byteSize").value(content.length))
			.andExpect(jsonPath("$.createdAt").value(org.hamcrest.Matchers.matchesPattern(ISO_UTC)))
			.andReturn();

		UUID imageId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		// 공개 URL에 기업 ID가 드러나지 않도록 key에는 이미지 ID만 있다.
		String storageKey = "product-images/" + imageId + "." + format.extension();
		assertThat((String) JsonPath.read(body(result), "$.url"))
			.isEqualTo(InMemoryImageStorage.PUBLIC_BASE_URL + "/" + storageKey);

		Map<String, Object> row = this.jdbc.queryForMap("select * from \"productImage\" where id = ?", imageId);
		assertThat(row).containsEntry("companyId", companyId)
			.containsEntry("imageType", "upload")
			.containsEntry("storageKey", storageKey)
			.containsEntry("mimeType", format.mimeType())
			.containsEntry("byteSize", content.length);
		assertThat(row.get("createdAt")).isNotNull();

		assertThat(this.storage.files).containsOnlyKeys(storageKey);
		assertThat(this.storage.files.get(storageKey).bytes()).isEqualTo(content);
		assertThat((String) JsonPath.read(body(result), "$.url")).doesNotContain(companyId.toString());
		assertThat(this.storage.files.get(storageKey).contentType()).isEqualTo(format.mimeType());
	}

	@Test
	@DisplayName("확장자·Content-Type은 png여도 내용이 JPEG이면 image/jpeg·.jpg로 저장한다")
	void formatComesFromContent() throws Exception {
		UUID companyId = insertCompany();

		MvcResult result = upload(companyId, filePart("photo.png", "image/png", TestImages.of(ImageFormat.JPEG)))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.mimeType").value("image/jpeg"))
			.andReturn();

		UUID imageId = UUID.fromString(JsonPath.read(body(result), "$.id"));
		assertThat(this.jdbc.queryForObject("select \"storageKey\" from \"productImage\" where id = ?", String.class,
				imageId))
			.isEqualTo("product-images/" + imageId + ".jpg");
		assertThat(this.storage.files.values()).singleElement()
			.extracting(InMemoryImageStorage.StoredFile::contentType)
			.isEqualTo("image/jpeg");
	}

	@Test
	@DisplayName("최대 크기(5MB)와 정확히 같은 파일은 저장된다")
	void acceptsExactlyMaxBytes() throws Exception {
		UUID companyId = insertCompany();

		upload(companyId, filePart("big.png", "image/png", TestImages.png(MAX_BYTES)))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.byteSize").value(MAX_BYTES));
		assertThat(countImages(companyId)).isEqualTo(1);
	}

	// ===== 거부 =====

	@Test
	@DisplayName("이름·Content-Type이 jpg여도 내용이 GIF·텍스트면 400 UNSUPPORTED_IMAGE_TYPE + allowedTypes이고 저장하지 않는다")
	void rejectsSpoofedContentType() throws Exception {
		UUID companyId = insertCompany();
		byte[] gif = Arrays.copyOf("GIF89a".getBytes(StandardCharsets.US_ASCII), 512);
		byte[] text = "이건 사진이 아니라 글입니다".getBytes(StandardCharsets.UTF_8);

		for (byte[] content : List.of(gif, text)) {
			MvcResult result = upload(companyId, filePart("photo.jpg", "image/jpeg", content)).andReturn();

			assertError(result, 400, ErrorCode.UNSUPPORTED_IMAGE_TYPE, ErrorCode.UNSUPPORTED_IMAGE_TYPE.message());
			assertThat((List<String>) JsonPath.read(body(result), "$.error.details.allowedTypes"))
				.containsExactlyElementsOf(ALLOWED_TYPES);
		}
		assertThat(countImages(companyId)).isZero();
		assertThat(this.storage.putKeys).isEmpty();
	}

	@Test
	@DisplayName("최대 크기보다 1바이트 크면 400 IMAGE_TOO_LARGE + maxBytes이고 메시지에 최대 크기를 안내한다")
	void rejectsOneByteOverMax() throws Exception {
		UUID companyId = insertCompany();

		MvcResult result = upload(companyId, filePart("big.png", "image/png", TestImages.png(MAX_BYTES + 1)))
			.andReturn();

		assertError(result, 400, ErrorCode.IMAGE_TOO_LARGE, "이미지는 최대 5MB까지 올릴 수 있습니다.");
		assertThat((Integer) JsonPath.read(body(result), "$.error.details.maxBytes")).isEqualTo(MAX_BYTES);
		assertThat(countImages(companyId)).isZero();
		assertThat(this.storage.putKeys).isEmpty();
	}

	@Test
	@DisplayName("Spring multipart 한도(6MB)를 넘는 요청도 400 IMAGE_TOO_LARGE + maxBytes다(실제 Tomcat)")
	void multipartLimitIsImageTooLarge() throws Exception {
		UUID companyId = insertCompany();
		byte[] content = TestImages.png(6 * 1024 * 1024 + 512 * 1024);
		String boundary = "----rocket" + UUID.randomUUID().toString().replace("-", "");

		HttpResponse<String> response = postToServer(companyId, "multipart/form-data; boundary=" + boundary,
				multipartBody(boundary, "big.png", content, true));

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE)).hasValueSatisfying(
				(type) -> assertThat(type).startsWith("application/json"));
		String requestId = response.headers().firstValue(RequestIdFilter.HEADER).orElseThrow();
		assertThat((String) JsonPath.read(response.body(), "$.error.code")).isEqualTo("IMAGE_TOO_LARGE");
		assertThat((String) JsonPath.read(response.body(), "$.error.requestId")).isEqualTo(requestId);
		assertThat((Integer) JsonPath.read(response.body(), "$.error.details.maxBytes")).isEqualTo(MAX_BYTES);
		assertThat(countImages(companyId)).isZero();
		assertThat(this.storage.putKeys).isEmpty();
	}

	@Test
	@DisplayName("빈 파일, file 파트 없음, file 파트 2개는 400 INVALID_INPUT(fields: file)이다")
	void rejectsMissingOrEmptyFile() throws Exception {
		UUID companyId = insertCompany();
		MockMultipartFile otherPart = new MockMultipartFile("image", "photo.jpg", "image/jpeg",
				TestImages.of(ImageFormat.JPEG));

		List<MockMultipartHttpServletRequestBuilder> requests = List.of(
				multipart(IMAGES).file(filePart("empty.jpg", "image/jpeg", new byte[0])),
				multipart(IMAGES).file(otherPart),
				multipart(IMAGES).file(filePart("a.jpg", "image/jpeg", TestImages.of(ImageFormat.JPEG)))
					.file(filePart("b.jpg", "image/jpeg", TestImages.of(ImageFormat.JPEG))));
		for (MockMultipartHttpServletRequestBuilder request : requests) {
			MvcResult result = this.mvc.perform(as(request, companyId, AccountRole.COMPANY)).andReturn();

			assertError(result, 400, ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message());
			assertThat((List<String>) JsonPath.read(body(result), "$.error.details.fields[*].field"))
				.containsExactly("file");
		}
		assertThat(countImages(companyId)).isZero();
		assertThat(this.storage.putKeys).isEmpty();
	}

	@Test
	@DisplayName("multipart/form-data가 아닌 요청은 415 UNSUPPORTED_MEDIA_TYPE이다")
	void rejectsNonMultipart() throws Exception {
		UUID companyId = insertCompany();

		MvcResult result = this.mvc
			.perform(as(post(IMAGES).contentType(MediaType.APPLICATION_JSON).content("{}"), companyId,
					AccountRole.COMPANY))
			.andReturn();

		assertError(result, 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE, ErrorCode.UNSUPPORTED_MEDIA_TYPE.message());
	}

	@Test
	@DisplayName("매직 바이트만 맞고 끝이 HTML인 JPEG·PNG, RIFF 길이가 맞지 않는 WebP는 400 UNSUPPORTED_IMAGE_TYPE이다")
	void rejectsMagicBytesWithHtmlTail() throws Exception {
		UUID companyId = insertCompany();

		for (ImageFormat format : ImageFormat.values()) {
			MvcResult result = upload(companyId,
					filePart("photo." + format.extension(), format.mimeType(), TestImages.withHtmlTail(format)))
				.andReturn();

			assertError(result, 400, ErrorCode.UNSUPPORTED_IMAGE_TYPE, ErrorCode.UNSUPPORTED_IMAGE_TYPE.message());
		}
		assertThat(countImages(companyId)).isZero();
		assertThat(this.storage.putKeys).isEmpty();
	}

	@Test
	@DisplayName("경계가 깨진(닫는 경계 없이 끝난) multipart 본문은 400 INVALID_INPUT이다(실제 Tomcat)")
	void rejectsBrokenMultipartBody() throws Exception {
		UUID companyId = insertCompany();
		String boundary = "----rocket" + UUID.randomUUID().toString().replace("-", "");

		HttpResponse<String> response = postToServer(companyId, "multipart/form-data; boundary=" + boundary,
				multipartBody(boundary, "photo.png", TestImages.of(ImageFormat.PNG), false));

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat((String) JsonPath.read(response.body(), "$.error.code")).isEqualTo("INVALID_INPUT");
		assertThat((String) JsonPath.read(response.body(), "$.error.requestId"))
			.isEqualTo(response.headers().firstValue(RequestIdFilter.HEADER).orElseThrow());
		assertThat(countImages(companyId)).isZero();
		assertThat(this.storage.putKeys).isEmpty();
	}

	// ===== 실패 처리 =====

	@Test
	@DisplayName("저장소 업로드가 실패하면 502 UPLOAD_FAILED이고 내부 정보 없이 응답하며, 같은 key 삭제를 시도하고 DB 행이 없다")
	void storageFailureIsUploadFailed() throws Exception {
		UUID companyId = insertCompany();
		this.storage.failPuts = true;

		MvcResult result = upload(companyId, filePart("photo.jpg", "image/jpeg", TestImages.of(ImageFormat.JPEG)))
			.andReturn();

		assertError(result, 502, ErrorCode.UPLOAD_FAILED, ErrorCode.UPLOAD_FAILED.message());
		assertThat(body(result)).contains("\"details\":{}")
			.doesNotContain("simulated")
			.doesNotContain("boom")
			.doesNotContain("product-images/");
		assertThat(this.storage.putKeys).hasSize(1);
		// 시간 초과 뒤 실제로 저장됐을 수 있어 같은 key 삭제를 시도한다.
		assertThat(this.storage.deletedKeys).containsExactlyElementsOf(this.storage.putKeys);
		assertThat(countImages(companyId)).isZero();
	}

	@Test
	@DisplayName("DB 저장이 실패하면 올린 파일 삭제를 시도하고 원래 오류(500)를 응답한다")
	void deletesUploadedFileWhenDatabaseFails() throws Exception {
		// 토큰은 유효하지만 company 행이 없는 기업 → productImage.companyId 외래 키 위반으로 insert가 실패한다.
		UUID missingCompanyId = UUID.randomUUID();

		MvcResult result = upload(missingCompanyId,
				filePart("photo.jpg", "image/jpeg", TestImages.of(ImageFormat.JPEG)))
			.andReturn();

		assertError(result, 500, ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.message());
		assertThat(this.storage.putKeys).singleElement()
			.satisfies((key) -> assertThat(key).matches("product-images/[0-9a-f-]{36}\\.jpg"));
		assertThat(this.storage.deletedKeys).containsExactlyElementsOf(this.storage.putKeys);
		assertThat(this.storage.files).isEmpty();
		assertThat(countImages(missingCompanyId)).isZero();
	}

	// ===== 역할 =====

	@Test
	@DisplayName("소비자·운영자 토큰은 403 FORBIDDEN, 토큰이 없으면 401 UNAUTHORIZED이고 저장하지 않는다")
	void onlyCompaniesCanUpload() throws Exception {
		byte[] content = TestImages.of(ImageFormat.PNG);

		assertError(this.mvc.perform(multipart(IMAGES).file(filePart("a.png", "image/png", content))).andReturn(),
				401, ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.message());
		for (AccountRole role : new AccountRole[] { AccountRole.CONSUMER, AccountRole.OPERATOR }) {
			MvcResult result = this.mvc
				.perform(as(multipart(IMAGES).file(filePart("a.png", "image/png", content)), UUID.randomUUID(), role))
				.andReturn();
			assertError(result, 403, ErrorCode.FORBIDDEN, ErrorCode.FORBIDDEN.message());
		}
		assertThat(this.storage.putKeys).isEmpty();
	}

	// ===== 수정본 저장 연동 (ROC-113) =====

	@Test
	@DisplayName("올린 이미지 ID로 자사 수정본을 저장할 수 있고, 다른 기업이 올린 이미지는 400 INVALID_INPUT이다")
	void uploadedImageCanBeUsedByOwnRevisionOnly() throws Exception {
		UUID companyA = insertCompany();
		UUID companyB = insertCompany();
		String imageOfA = uploadedImageId(companyA);
		String imageOfB = uploadedImageId(companyB);
		int leafCategoryId = insertLeafCategory();
		UUID draftOfA = createDraft(companyA);

		saveRevision(companyA, draftOfA, revision(leafCategoryId, imageOfA)).andExpect(status().isCreated());
		assertThat(this.jdbc.queryForObject("""
				select "mainProductImageId" from "productRevision" where "productDraftId" = ?
				""", UUID.class, draftOfA)).hasToString(imageOfA);

		MvcResult result = saveRevision(companyA, draftOfA, revision(leafCategoryId, imageOfB)).andReturn();
		assertThat(result.getResponse().getStatus()).isEqualTo(400);
		assertThat((String) JsonPath.read(body(result), "$.error.code")).isEqualTo("INVALID_INPUT");
		assertThat((List<String>) JsonPath.read(body(result), "$.error.details.fields[*].field"))
			.containsExactly("mainProductImageId");
	}

	// ===== 도우미 =====

	private org.springframework.test.web.servlet.ResultActions upload(UUID companyId, MockMultipartFile file)
			throws Exception {
		return this.mvc.perform(as(multipart(IMAGES).file(file), companyId, AccountRole.COMPANY));
	}

	private String uploadedImageId(UUID companyId) throws Exception {
		MvcResult result = upload(companyId, filePart("photo.jpg", "image/jpeg", TestImages.of(ImageFormat.JPEG)))
			.andExpect(status().isCreated())
			.andReturn();
		return JsonPath.read(body(result), "$.id");
	}

	private UUID createDraft(UUID companyId) throws Exception {
		MvcResult result = this.mvc
			.perform(as(post("/api/v1/product-drafts"), companyId, AccountRole.COMPANY)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"entryPath\":\"direct\"}"))
			.andExpect(status().isCreated())
			.andReturn();
		return UUID.fromString(JsonPath.read(body(result), "$.id"));
	}

	private org.springframework.test.web.servlet.ResultActions saveRevision(UUID companyId, UUID draftId,
			Map<String, Object> body) throws Exception {
		return this.mvc.perform(as(post("/api/v1/product-drafts/" + draftId + "/revisions"), companyId,
				AccountRole.COMPANY)
			.contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(body)));
	}

	private static Map<String, Object> revision(int categoryId, String imageId) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", "테스트 그래놀라바");
		body.put("categoryId", categoryId);
		body.put("price", 3000);
		body.put("totalAmount", 600);
		body.put("unitLabel", "120g");
		body.put("keyFeatures", "간편 조리");
		body.put("description", "기업이 쓴 상품 설명");
		body.put("mainProductImageId", imageId);
		return body;
	}

	private UUID insertCompany() {
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values ('가온식품', ?, ?, 'unused')
				returning id
				""", UUID.class, bizRegNo, loginId);
	}

	private int insertLeafCategory() {
		Integer parent = null;
		for (int depth = 1; depth <= 3; depth++) {
			parent = this.jdbc.queryForObject("""
					insert into category (depth, "parentCategoryId", name, "naverCategoryCode") values (?, ?, ?, 'T-' || gen_random_uuid()) returning id
					""", Integer.class, depth, parent, "카테고리-" + UUID.randomUUID());
		}
		return parent;
	}

	private int countImages(UUID companyId) {
		return this.jdbc.queryForObject("select count(*) from \"productImage\" where \"companyId\" = ?",
				Integer.class, companyId);
	}

	private <B extends AbstractMockHttpServletRequestBuilder<B>> B as(B request, UUID accountId, AccountRole role) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(accountId, role));
	}

	private static MockMultipartFile filePart(String filename, String contentType, byte[] content) {
		return new MockMultipartFile("file", filename, contentType, content);
	}

	/**
	 * file 파트 하나짜리 multipart 본문. closed가 false면 닫는 경계 없이 끝나는 깨진 본문이다.
	 */
	private static byte[] multipartBody(String boundary, String filename, byte[] content, boolean closed)
			throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.write(("--" + boundary + "\r\n" + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename
				+ "\"\r\n" + "Content-Type: image/png\r\n\r\n")
			.getBytes(StandardCharsets.US_ASCII));
		out.write(content);
		if (closed) {
			out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
		}
		return out.toByteArray();
	}

	// MockMvc는 multipart 해석(한도·깨진 본문)을 흉내 내지 못해 실제 Tomcat에 보낸다.
	private HttpResponse<String> postToServer(UUID companyId, String contentType, byte[] body) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + IMAGES))
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + this.tokens.issueAccessToken(companyId, AccountRole.COMPANY))
			.header(HttpHeaders.CONTENT_TYPE, contentType)
			.POST(HttpRequest.BodyPublishers.ofByteArray(body))
			.build();
		try (HttpClient client = HttpClient.newHttpClient()) {
			return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		}
	}

	private static String body(MvcResult result) throws Exception {
		return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private static void assertError(MvcResult result, int status, ErrorCode code, String message) throws Exception {
		assertThat(result.getResponse().getStatus()).isEqualTo(status);
		assertThat(result.getResponse().getContentType()).startsWith("application/json");
		String requestId = result.getResponse().getHeader(RequestIdFilter.HEADER);
		assertThat(requestId).startsWith("req_");
		String body = body(result);
		assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo(code.name());
		assertThat((String) JsonPath.read(body, "$.error.message")).isEqualTo(message);
		assertThat((String) JsonPath.read(body, "$.error.requestId")).isEqualTo(requestId);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class FakeStorageConfig {

		@Bean
		@Primary
		InMemoryImageStorage inMemoryImageStorage() {
			return new InMemoryImageStorage();
		}

	}

}
