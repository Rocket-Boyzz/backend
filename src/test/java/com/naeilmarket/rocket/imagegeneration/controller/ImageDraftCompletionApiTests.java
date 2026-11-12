package com.naeilmarket.rocket.imagegeneration.controller;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.ai.job.store.AiJobStore;
import com.naeilmarket.rocket.ai.job.store.StoredAiJob;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.imagegeneration.ImageGenerationApiTestBase;
import com.naeilmarket.rocket.productimage.TestImages;
import com.naeilmarket.rocket.productimage.service.ImageFormat;

import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ROC-303: 작업 조회 {@code GET /api/v1/ai-jobs/{jobId}}의 {@code image_draft} 완료 처리(ai ADR 2026-11-12 대표 이미지 생성 §1·§3·§4). AI가 {@code COMPLETED}를
 * 처음 줄 때 base64를 풀어 형식을 다시 검사하고, 저장소에 {@code product-images/{imageId}.webp}로 올리고, {@code productImage(generated)}와 생성 기록
 * 완료를 저장한 뒤 결과를 {@code { image, style, check, attemptNo, remainingRetries }}로 바꿔 보관한다. base64는 응답·보관소 어디에도 남기지 않는다.
 */
@ExtendWith(OutputCaptureExtension.class)
class ImageDraftCompletionApiTests extends ImageGenerationApiTestBase {

	private static final String AI_JOBS = "/api/v1/ai-jobs/";

	private static final Instant NOW = Instant.parse("2026-11-12T03:00:00Z");

	@Autowired
	private AiJobStore aiJobStore;

	// ===== 완료 =====

	@Test
	@DisplayName("ROC-303: AI가 COMPLETED를 주면 저장소·DB에 저장하고 결과를 { image: { id, url, mimeType }, style, check, attemptNo, remainingRetries }로 바꿔 준다. base64·promptVersion은 주지 않는다")
	void completedJobIsStoredAndConverted() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		String base64 = webpBase64();
		aiCompleted(jobId, base64, "package", "{\"result\":\"pass\",\"reasons\":[]}");

		MvcResult result = poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.jobId").value(jobId))
			.andExpect(jsonPath("$.type").value("image_draft"))
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andExpect(jsonPath("$.traceId").value("run-img-1"))
			.andExpect(jsonPath("$.result.style").value("package"))
			.andExpect(jsonPath("$.result.check.result").value("pass"))
			.andExpect(jsonPath("$.result.check.reasons.length()").value(0))
			.andExpect(jsonPath("$.result.attemptNo").value(1))
			.andExpect(jsonPath("$.result.remainingRetries").value(2))
			.andExpect(jsonPath("$.result.image.mimeType").value("image/webp"))
			.andReturn();

		String response = result.getResponse().getContentAsString();
		JsonNode json = JSON.readTree(response);
		assertThat(json.get("result").propertyNames()).containsExactlyInAnyOrder("image", "style", "check", "attemptNo",
				"remainingRetries");
		assertThat(json.get("result").get("image").propertyNames()).containsExactlyInAnyOrder("id", "url", "mimeType");
		assertThat(response).doesNotContain(base64).doesNotContain("base64").doesNotContain("promptVersion");

		UUID imageId = UUID.fromString(json.at("/result/image/id").stringValue());
		String storageKey = "product-images/" + imageId + ".webp";
		assertThat(json.at("/result/image/url").stringValue()).isEqualTo("https://cdn.test/media/" + storageKey);
		assertThat(this.storage.files).containsOnlyKeys(storageKey);
		assertThat(this.storage.files.get(storageKey)).isEqualTo(TestImages.of(ImageFormat.WEBP));
		assertThat(this.storage.putKeys).containsExactly(storageKey);

		Map<String, Object> image = this.jdbc.queryForMap("select * from \"productImage\" where id = ?", imageId);
		assertThat(image.get("imageType")).isEqualTo("generated");
		assertThat(image.get("companyId")).isEqualTo(f.companyId());
		assertThat(image.get("storageKey")).isEqualTo(storageKey);
		assertThat(image.get("mimeType")).isEqualTo("image/webp");
		assertThat(image.get("byteSize")).isEqualTo(TestImages.of(ImageFormat.WEBP).length);
		Map<String, Object> row = generationRow(jobId);
		assertThat(row.get("status")).isEqualTo("completed");
		assertThat(row.get("productImageId")).isEqualTo(imageId);
		assertThat(row.get("completedAt")).isNotNull();
	}

	@Test
	@DisplayName("ROC-303: check(경고 사유 포함)는 AI가 준 그대로 결과에 싣고 DB에는 저장하지 않는다. warn이어도 결과를 막지 않는다")
	void checkIsPassedThroughButNotStored() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		aiCompleted(jobId, webpBase64(), "combo", "{\"result\":\"warn\",\"reasons\":[\"brand_trace\",\"extra_text\"]}");

		poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andExpect(jsonPath("$.result.style").value("combo"))
			.andExpect(jsonPath("$.result.check.result").value("warn"))
			.andExpect(jsonPath("$.result.check.reasons[0]").value("brand_trace"))
			.andExpect(jsonPath("$.result.check.reasons[1]").value("extra_text"));

		List<String> columns = this.jdbc.queryForList("select column_name from information_schema.columns "
				+ "where table_name in ('productImageGeneration', 'productImage') and table_schema = current_schema()",
				String.class);
		assertThat(columns).noneMatch((column) -> column.toLowerCase().contains("check")
				|| column.toLowerCase().contains("reason") || column.toLowerCase().contains("style"));
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "{\"result\":\"fail\",\"reasons\":[\"props\"]}", "{\"result\":\"PASS\",\"reasons\":[]}",
			"{\"result\":1,\"reasons\":[]}", "{\"reasons\":[\"props\"]}", "\"warn\"", "[]" })
	@DisplayName("ROC-303: check.result가 pass·warn·unchecked가 아니거나 check가 객체가 아니면 {result: unchecked, reasons: []}로 바꿔 준다")
	void invalidCheckBecomesUnchecked(String checkJson) throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		aiCompleted(jobId, webpBase64(), "package", checkJson);

		poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andExpect(jsonPath("$.result.check.result").value("unchecked"))
			.andExpect(jsonPath("$.result.check.reasons.length()").value(0))
			.andExpect(jsonPath("$.result.check.length()").value(2));
	}

	@Test
	@DisplayName("ROC-303: check.reasons는 brand_trace·extra_text·title_mismatch·props만 받고 계약 밖 항목·문자열이 아닌 항목만 버린다(result와 나머지 사유는 그대로)")
	void unknownReasonsAreDropped() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		aiCompleted(jobId, webpBase64(), "package",
				"{\"result\":\"warn\",\"reasons\":[\"brand_trace\",\"<script>\",1,null,\"props\",\"brand_trace\",\"other\"]}");

		poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.result.check.result").value("warn"))
			.andExpect(jsonPath("$.result.check.reasons.length()").value(2))
			.andExpect(jsonPath("$.result.check.reasons[0]").value("brand_trace"))
			.andExpect(jsonPath("$.result.check.reasons[1]").value("props"));
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "title_mismatch", "extra_text" })
	@DisplayName("ROC-303: 계약에 있는 사유(title_mismatch·extra_text)는 그대로 준다")
	void knownReasonsAreKept(String reason) throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		aiCompleted(jobId, webpBase64(), "package", "{\"result\":\"warn\",\"reasons\":[\"" + reason + "\"]}");

		poll(f.companyId(), jobId).andExpect(jsonPath("$.result.check.reasons[0]").value(reason));
	}

	@Test
	@DisplayName("ROC-303: reasons가 배열이 아니거나 없으면 빈 목록이다")
	void reasonsNotAnArrayBecomeEmpty() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		aiCompleted(jobId, webpBase64(), "package", "{\"result\":\"warn\",\"reasons\":\"props\"}");

		poll(f.companyId(), jobId).andExpect(jsonPath("$.result.check.result").value("warn"))
			.andExpect(jsonPath("$.result.check.reasons.length()").value(0));
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "\"other\"", "\"Package\"", "1", "null", "\"\"" })
	@DisplayName("ROC-303: style은 package·combo만 받고 그 밖의 값(없음 포함)은 null이다")
	void unknownStyleBecomesNull(String styleJson) throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + jobId
				+ "\",\"type\":\"image_draft\",\"status\":\"COMPLETED\",\"result\":{\"style\":" + styleJson
				+ ",\"image\":{\"mimeType\":\"image/webp\",\"base64\":\"" + webpBase64()
				+ "\"},\"check\":{\"result\":\"pass\",\"reasons\":[]}}}");

		poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andExpect(jsonPath("$.result.style").value(org.hamcrest.Matchers.nullValue()))
			.andExpect(jsonPath("$.result.image.id").isNotEmpty());
	}

	@Test
	@DisplayName("ROC-303: style이 combo면 그대로 준다")
	void comboStyleIsKept() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		aiCompleted(jobId, webpBase64(), "combo", "{\"result\":\"pass\",\"reasons\":[]}");

		poll(f.companyId(), jobId).andExpect(jsonPath("$.result.style").value("combo"));
	}

	@Test
	@DisplayName("ROC-303: 완료 결과가 보관소(서버 메모리)에도 base64 없이 변환된 값으로만 남고, 다시 조회해도 같은 결과이며 저장소에 다시 올리지 않고 AI도 다시 부르지 않는다")
	void convertedResultIsKeptWithoutBase64() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		String base64 = webpBase64();
		aiCompleted(jobId, base64, "package", "{\"result\":\"pass\",\"reasons\":[]}");

		String first = poll(f.companyId(), jobId).andReturn().getResponse().getContentAsString();
		int aiGets = this.ai.requests("GET", "/ai/v1/jobs/" + jobId).size();
		String second = poll(f.companyId(), jobId).andReturn().getResponse().getContentAsString();

		StoredAiJob stored = this.aiJobStore.find(jobId).orElseThrow();
		assertThat(stored.result().toString()).doesNotContain(base64).doesNotContain("base64");
		assertThat(stored.result().at("/image/id").stringValue()).isNotBlank();
		assertThat(JSON.readTree(second)).isEqualTo(JSON.readTree(first));
		assertThat(this.ai.requests("GET", "/ai/v1/jobs/" + jobId)).hasSize(aiGets);
		assertThat(this.storage.putKeys).hasSize(1);
		assertThat(this.jdbc.queryForObject("select count(*) from \"productImage\" where \"companyId\" = ?",
				Integer.class, f.companyId()))
			.isEqualTo(1);
	}

	@Test
	@DisplayName("ROC-303: 같은 작업을 동시에 조회해도 이미지는 한 번만 저장하고 모든 응답이 같은 image.id를 준다")
	void concurrentPollsStoreOnce() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		// AI 응답을 늦춰 모든 조회가 완료 처리 앞에서 함께 만나게 한다.
		this.ai.respondAfter("GET", "/ai/v1/jobs/" + jobId, 200, completedJson(jobId, webpBase64(), "package",
				"{\"result\":\"pass\",\"reasons\":[]}"), 300);

		int threads = 6;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<Future<String>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				Callable<String> poll = () -> {
					start.await();
					return poll(f.companyId(), jobId).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
				};
				futures.add(pool.submit(poll));
			}
			start.countDown();
			List<String> ids = new ArrayList<>();
			for (Future<String> future : futures) {
				String body = future.get(30, TimeUnit.SECONDS);
				assertThat(JsonPath.<String>read(body, "$.status")).isEqualTo("COMPLETED");
				assertThat(body).doesNotContain("base64");
				ids.add(JsonPath.read(body, "$.result.image.id"));
			}
			assertThat(ids).hasSize(threads).containsOnly(ids.get(0));
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(this.storage.putKeys).hasSize(1);
		assertThat(this.jdbc.queryForObject("select count(*) from \"productImage\" where \"companyId\" = ?",
				Integer.class, f.companyId()))
			.isEqualTo(1);
		assertThat(generationRow(jobId).get("status")).isEqualTo("completed");
		assertThat(this.aiJobStore.find(jobId).orElseThrow().result().toString()).doesNotContain("base64");
	}

	@Test
	@DisplayName("ROC-303: 두 번째 시도의 완료 결과는 attemptNo 2, remainingRetries 1이다")
	void secondAttemptNumbers() throws Exception {
		Fixture f = fixture();
		String first = submit(f);
		aiCompleted(first, webpBase64(), "package", "{\"result\":\"pass\",\"reasons\":[]}");
		poll(f.companyId(), first).andExpect(jsonPath("$.result.attemptNo").value(1));

		Map<String, Object> changed = body(f);
		changed.put("keyFeatures", "바뀐 특징");
		String second = aiAccepts("CREATED");
		generate(f.companyId(), changed).andExpect(status().isAccepted());
		aiCompleted(second, webpBase64(), "package", "{\"result\":\"pass\",\"reasons\":[]}");

		poll(f.companyId(), second).andExpect(status().isOk())
			.andExpect(jsonPath("$.result.attemptNo").value(2))
			.andExpect(jsonPath("$.result.remainingRetries").value(1));
	}

	@Test
	@DisplayName("ROC-303: 다른 기업은 완료된 이미지 작업을 조회할 수 없다(403 FORBIDDEN_COMPANY). 다른 기업의 조회는 이미지를 저장하지도 않는다")
	void otherCompanyCannotRead() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		aiCompleted(jobId, webpBase64(), "package", "{\"result\":\"pass\",\"reasons\":[]}");

		poll(insertCompany(), jobId).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.error.code").value("FORBIDDEN_COMPANY"));

		assertThat(this.storage.putKeys).isEmpty();
		assertThat(generationRow(jobId).get("status")).isEqualTo("requested");
	}

	// ===== 큰 응답 =====

	@Test
	@DisplayName("ROC-303: AI 응답이 기본 상한(1MiB)을 넘는 큰 이미지(base64 약 1.6MB)도 image_draft 작업 조회에서 정상 저장한다")
	void largeImageOverDefaultResponseLimitIsStored() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		byte[] image = TestImages.webp(1_200_000);
		String base64 = Base64.getEncoder().encodeToString(image);
		assertThat(base64.length()).isGreaterThan(1024 * 1024);
		aiCompleted(jobId, base64, "package", "{\"result\":\"pass\",\"reasons\":[]}");

		MvcResult result = poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andReturn();

		String body = result.getResponse().getContentAsString();
		assertThat(body).doesNotContain("base64");
		UUID imageId = UUID.fromString(JsonPath.read(body, "$.result.image.id"));
		assertThat(this.storage.files.get("product-images/" + imageId + ".webp")).isEqualTo(image);
		assertThat(this.jdbc.queryForObject("select \"byteSize\" from \"productImage\" where id = ?", Integer.class,
				imageId))
			.isEqualTo(image.length);
	}

	@Test
	@DisplayName("ROC-303: 업로드 최대 크기(5MB)보다 조금 큰 이미지는 응답은 읽되 저장하지 않고 FAILED(UPLOAD_FAILED)로 보인다")
	void imageOverMaxBytesButWithinResponseLimitFails() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		byte[] image = TestImages.webp(5 * 1024 * 1024 + 1024);
		aiCompleted(jobId, Base64.getEncoder().encodeToString(image), "package", "{\"result\":\"pass\",\"reasons\":[]}");

		poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("FAILED"))
			.andExpect(jsonPath("$.error.code").value("UPLOAD_FAILED"));

		assertThat(this.storage.putKeys).isEmpty();
		assertThat(generationRow(jobId).get("status")).isEqualTo("failed");
	}

	@Test
	@DisplayName("ROC-303: 응답이 image_draft의 상한(5MB의 base64 + 여유)도 넘으면 503 AI_UNAVAILABLE이고 크기만 담은 WARN을 남기며 작업은 진행 중으로 남는다")
	void responseOverImageLimitIsUnavailable(CapturedOutput output) throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		byte[] image = TestImages.webp(6 * 1024 * 1024);
		String base64 = Base64.getEncoder().encodeToString(image);
		aiCompleted(jobId, base64, "package", "{\"result\":\"pass\",\"reasons\":[]}");

		poll(f.companyId(), jobId).andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"));

		assertThat(output.getAll()).contains("operation=getJob").contains("limitBytes=").doesNotContain(base64.substring(0, 200));
		assertThat(this.storage.putKeys).isEmpty();
		assertThat(generationRow(jobId).get("status")).isEqualTo("requested");
		assertThat(this.aiJobStore.find(jobId).orElseThrow().isActive()).isTrue();
	}

	@Test
	@DisplayName("ROC-303: 다른 작업 종류(설명 초안)의 응답 상한은 그대로 1MiB다")
	void otherTypesKeepOneMebibyteLimit() throws Exception {
		UUID companyId = insertCompany();
		String jobId = "ai-intro-" + UUID.randomUUID();
		this.aiJobStore.add(jobId, "intro_draft", companyId, "intro_draft:" + jobId,
				com.naeilmarket.rocket.ai.client.AiJobStatus.CREATED);
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + jobId
				+ "\",\"type\":\"intro_draft\",\"status\":\"COMPLETED\",\"result\":{\"description\":\""
				+ "x".repeat(1_200_000) + "\"}}");

		poll(companyId, jobId).andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.error.code").value("AI_UNAVAILABLE"));
	}

	// ===== 저장 실패 =====

	@Test
	@DisplayName("ROC-303: 저장소 업로드가 실패하면 작업을 FAILED(UPLOAD_FAILED)로 보이고 이미지 행을 만들지 않으며 생성 기록은 failed로 둔다(횟수에 넣지 않는다)")
	void uploadFailureFailsTheJob(CapturedOutput output) throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		aiCompleted(jobId, webpBase64(), "package", "{\"result\":\"pass\",\"reasons\":[]}");
		this.storage.failPuts = true;

		poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("FAILED"))
			.andExpect(jsonPath("$.error.code").value("UPLOAD_FAILED"))
			.andExpect(jsonPath("$.error.message").isNotEmpty())
			.andExpect(jsonPath("$.result").doesNotExist());

		assertThat(this.jdbc.queryForObject("select count(*) from \"productImage\" where \"companyId\" = ?",
				Integer.class, f.companyId()))
			.isZero();
		assertThat(generationRow(jobId).get("status")).isEqualTo("failed");
		assertThat(generationRow(jobId).get("productImageId")).isNull();
		// 시간 초과 뒤 실제로는 저장됐을 수 있어 같은 key를 지워 본다(업로드 ADR과 같다).
		assertThat(this.storage.deletedKeys).containsExactlyElementsOf(this.storage.putKeys);
		assertThat(output.getAll()).doesNotContain(webpBase64());
		this.storage.reset();

		// 끝난(FAILED) 작업은 다시 처리하지 않고, 실패한 시도는 횟수에서 빠져 같은 입력으로 다시 시도할 수 있다.
		poll(f.companyId(), jobId).andExpect(jsonPath("$.status").value("FAILED"));
		assertThat(this.storage.putKeys).isEmpty();
		aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted()).andExpect(jsonPath("$.attemptNo").value(1));
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "invalidBase64", "notWebp", "noImage", "emptyImage" })
	@DisplayName("ROC-303: base64를 풀 수 없거나 WebP가 아니거나 이미지가 없으면 저장하지 않고 FAILED(UPLOAD_FAILED)로 보이며 기록은 failed다")
	void unusableImageFailsTheJob(String kind) throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		String result = switch (kind) {
			case "invalidBase64" -> imageResult("%%%not-base64%%%");
			case "notWebp" -> imageResult(Base64.getEncoder().encodeToString(TestImages.of(ImageFormat.PNG)));
			case "emptyImage" -> imageResult("");
			default -> "{\"style\":\"package\",\"check\":{\"result\":\"pass\",\"reasons\":[]}}";
		};
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + jobId
				+ "\",\"type\":\"image_draft\",\"status\":\"COMPLETED\",\"traceId\":\"run-img-1\",\"result\":" + result + "}");

		poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("FAILED"))
			.andExpect(jsonPath("$.error.code").value("UPLOAD_FAILED"));

		assertThat(this.storage.putKeys).isEmpty();
		assertThat(this.jdbc.queryForObject("select count(*) from \"productImage\" where \"companyId\" = ?",
				Integer.class, f.companyId()))
			.isZero();
		assertThat(generationRow(jobId).get("status")).isEqualTo("failed");
	}

	@Test
	@DisplayName("ROC-303: 이 작업의 생성 기록이 없으면 저장하지 않고 FAILED(UPLOAD_FAILED)로 보인다")
	void missingGenerationRecordFailsTheJob() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		this.jdbc.update("delete from \"productImageGeneration\" where \"aiJobId\" = ?", jobId);
		aiCompleted(jobId, webpBase64(), "package", "{\"result\":\"pass\",\"reasons\":[]}");

		poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("FAILED"))
			.andExpect(jsonPath("$.error.code").value("UPLOAD_FAILED"));

		assertThat(this.storage.putKeys).isEmpty();
	}

	// ===== AI 실패 =====

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "IMAGE_GENERATION_FAILED", "RESULT_EXPIRED" })
	@DisplayName("ROC-303: AI 작업이 FAILED(IMAGE_GENERATION_FAILED·RESULT_EXPIRED)이면 AI의 오류를 그대로 주고 생성 기록을 failed로 바꿔 횟수를 돌려준다")
	void aiFailureMarksRecordFailed(String code) throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, "{\"jobId\":\"" + jobId
				+ "\",\"type\":\"image_draft\",\"status\":\"FAILED\",\"traceId\":\"run-img-2\",\"error\":{\"code\":\""
				+ code + "\",\"message\":\"AI가 쓴 문장\",\"details\":{\"traceId\":\"run-img-2\"}}}");

		poll(f.companyId(), jobId).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("FAILED"))
			.andExpect(jsonPath("$.error.code").value(code))
			.andExpect(jsonPath("$.error.message").value("AI가 쓴 문장"));

		assertThat(generationRow(jobId).get("status")).isEqualTo("failed");
		assertThat(this.storage.putKeys).isEmpty();
		// 같은 입력으로 다시 시도할 수 있고 횟수는 처음부터다.
		aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted()).andExpect(jsonPath("$.attemptNo").value(1));
	}

	@Test
	@DisplayName("ROC-303: AI가 작업을 모른다(404 JOB_NOT_FOUND)고 하면 작업 조회는 404이고 생성 기록은 failed로 바꾼다")
	void aiLostTheJob() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 404,
				"{\"error\":{\"code\":\"JOB_NOT_FOUND\",\"message\":\"작업이 없습니다.\",\"details\":{}}}");

		poll(f.companyId(), jobId).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error.code").value("JOB_NOT_FOUND"));

		assertThat(generationRow(jobId).get("status")).isEqualTo("failed");
	}

	@Test
	@DisplayName("ROC-303: 아직 진행 중이면 생성 기록과 저장소를 그대로 둔다")
	void runningJobChangesNothing() throws Exception {
		Fixture f = fixture();
		String jobId = submit(f);
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200,
				"{\"jobId\":\"" + jobId + "\",\"type\":\"image_draft\",\"status\":\"RUNNING\",\"traceId\":\"run-img-3\"}");

		poll(f.companyId(), jobId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RUNNING"));

		assertThat(generationRow(jobId).get("status")).isEqualTo("requested");
		assertThat(this.storage.putKeys).isEmpty();
	}

	// ===== 10분이 지난 기록 =====

	@Test
	@DisplayName("ROC-303: requested로 10분이 지나 failed로 바뀐 기록도 그 뒤 AI 완료가 확인되면 정상 저장하고 completed로 바꾼다")
	void lateCompletionAfterExpiryIsStored() throws Exception {
		this.clock.fixAt(NOW);
		Fixture f = fixture();
		String oldJob = submit(f);

		// 10분이 지난 뒤 같은 그룹의 새 요청이 오래된 requested를 failed로 바꾼다.
		this.clock.fixAt(NOW.plus(Duration.ofMinutes(11)));
		String newJob = aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted()).andExpect(jsonPath("$.attemptNo").value(1));
		assertThat(generationRow(oldJob).get("status")).isEqualTo("failed");

		aiCompleted(oldJob, webpBase64(), "package", "{\"result\":\"pass\",\"reasons\":[]}");
		poll(f.companyId(), oldJob).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("COMPLETED"))
			.andExpect(jsonPath("$.result.attemptNo").value(1));

		Map<String, Object> row = generationRow(oldJob);
		assertThat(row.get("status")).isEqualTo("completed");
		assertThat(row.get("productImageId")).isNotNull();
		assertThat(this.storage.putKeys).hasSize(1);
		assertThat(generationRow(newJob).get("status")).isEqualTo("requested");
	}

	@Test
	@DisplayName("ROC-303: 10분이 지났지만 아직 failed로 바뀌지 않은(requested) 기록도 완료가 확인되면 completed로 바꾼다")
	void lateCompletionBeforeSweepIsStored() throws Exception {
		this.clock.fixAt(NOW);
		Fixture f = fixture();
		String jobId = submit(f);
		this.clock.fixAt(NOW.plus(Duration.ofMinutes(30)));
		aiCompleted(jobId, webpBase64(), "package", "{\"result\":\"pass\",\"reasons\":[]}");

		poll(f.companyId(), jobId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));

		assertThat(generationRow(jobId).get("status")).isEqualTo("completed");
	}

	// ===== 도우미 =====

	/** 생성 요청을 접수시키고 AI jobId를 돌려준다. */
	private String submit(Fixture f) throws Exception {
		String jobId = aiAccepts("CREATED");
		generate(f.companyId(), body(f)).andExpect(status().isAccepted());
		return jobId;
	}

	private org.springframework.test.web.servlet.ResultActions poll(UUID companyId, String jobId) throws Exception {
		return this.mvc.perform(as(get(AI_JOBS + jobId), companyId, AccountRole.COMPANY));
	}

	private void aiCompleted(String jobId, String base64, String style, String checkJson) {
		this.ai.respond("GET", "/ai/v1/jobs/" + jobId, 200, completedJson(jobId, base64, style, checkJson));
	}

	private static String completedJson(String jobId, String base64, String style, String checkJson) {
		return "{\"jobId\":\"" + jobId + "\",\"type\":\"image_draft\",\"status\":\"COMPLETED\",\"traceId\":\"run-img-1\","
				+ "\"result\":{\"style\":\"" + style + "\",\"promptVersion\":\"" + style + "-v2.3\",\"image\":"
				+ "{\"mimeType\":\"image/webp\",\"base64\":\"" + base64 + "\",\"width\":1024,\"height\":1024},"
				+ "\"check\":" + checkJson + "}}";
	}

	private static String imageResult(String base64) {
		return "{\"style\":\"package\",\"promptVersion\":\"package-v2.3\",\"image\":{\"mimeType\":\"image/webp\","
				+ "\"base64\":\"" + base64 + "\",\"width\":1024,\"height\":1024},"
				+ "\"check\":{\"result\":\"pass\",\"reasons\":[]}}";
	}

}
