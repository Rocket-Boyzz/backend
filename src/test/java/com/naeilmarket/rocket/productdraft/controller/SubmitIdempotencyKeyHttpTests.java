package com.naeilmarket.rocket.productdraft.controller;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jayway.jsonpath.JsonPath;
import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.idempotency.IdempotencyService;
import com.naeilmarket.rocket.common.security.AccountRole;
import com.naeilmarket.rocket.common.security.JwtTokenService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 Tomcat(임의 포트)이 {@code Idempotency-Key} 헤더 바이트를 어떻게 넘기는지 확인한다. MockMvc는 HTTP 해석을 거치지
 * 않아 앞뒤 공백·비ASCII 처리를 볼 수 없다. 헤더 바이트를 그대로 보내려고 소켓에 HTTP/1.0 요청을 직접 쓴다.
 *
 * <p>
 * 확인한 동작: Tomcat은 값 앞뒤의 공백·탭을 잘라 넘기고, 바이트를 ISO-8859-1(한 바이트 = 한 글자)로 읽는다. 그래서 길이 상한
 * 255자는 헤더 값 255바이트이고, UTF-8 한글은 제어 문자(U+0080~U+009F)가 섞여 Spring Security 방화벽이 거부한다(400).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class SubmitIdempotencyKeyHttpTests {

	@Value("${local.server.port}")
	private int port;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtTokenService tokens;

	@Test
	@DisplayName("앞뒤 공백·탭은 Tomcat이 잘라서, 공백을 붙인 키와 붙이지 않은 키는 같은 키로 재생된다")
	void surroundingWhitespaceIsTrimmed() throws Exception {
		UUID companyId = insertCompany();
		UUID draftId = draftWithRevision(companyId);
		String key = "submit-" + UUID.randomUUID();

		Response padded = submit(companyId, draftId, ascii(" \t " + key + " \t "));
		Response plain = submit(companyId, draftId, ascii(key));

		assertThat(padded.status()).isEqualTo(201);
		assertThat(plain.status()).isEqualTo(201);
		assertThat(plain.body()).isEqualTo(padded.body());
		assertThat(storedKeys(companyId)).containsExactly(key);
	}

	@Test
	@DisplayName("공백·탭만 보내면 빈 값이 되어 400 INVALID_INPUT(Idempotency-Key)이다")
	void whitespaceOnlyIsEmpty() throws Exception {
		UUID companyId = insertCompany();
		UUID draftId = draftWithRevision(companyId);

		assertInvalidKey(submit(companyId, draftId, ascii("  \t  ")));
		assertThat(reviewsOf(draftId)).isZero();
	}

	@Test
	@DisplayName("UTF-8 한글 키는 500이 아니라 400 INVALID_INPUT(Idempotency-Key)이고 심사가 생기지 않는다")
	void utf8KoreanKeyIsRejected() throws Exception {
		UUID companyId = insertCompany();
		UUID draftId = draftWithRevision(companyId);

		assertInvalidKey(submit(companyId, draftId, "진열요청-키".getBytes(StandardCharsets.UTF_8)));
		assertThat(reviewsOf(draftId)).isZero();
	}

	@Test
	@DisplayName("다른 기업의 등록 건이면 헤더 값이 거부되는 키라도 403 FORBIDDEN_COMPANY가 먼저다")
	void ownershipComesBeforeRejectedKey() throws Exception {
		UUID owner = insertCompany();
		UUID draftId = draftWithRevision(owner);

		Response response = submit(insertCompany(), draftId, "진열요청-키".getBytes(StandardCharsets.UTF_8));

		assertThat(response.status()).isEqualTo(403);
		assertThat((String) JsonPath.read(response.body(), "$.error.code")).isEqualTo("FORBIDDEN_COMPANY");
	}

	@Test
	@DisplayName("길이 상한은 헤더 값 255바이트다: 1바이트 문자(Latin-1) 255개는 받고 256개는 400이다")
	void lengthLimitIsInBytes() throws Exception {
		UUID companyId = insertCompany();
		byte[] latin255 = new byte[255];
		Arrays.fill(latin255, (byte) 0xE9); // ISO-8859-1의 é
		byte[] latin256 = Arrays.copyOf(latin255, 256);
		latin256[255] = (byte) 0xE9;

		assertThat(submit(companyId, draftWithRevision(companyId), latin255).status()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("""
				select char_length("idempotencyKey") from "idempotencyRecord" where "accountId" = ?
				""", Integer.class, companyId)).isEqualTo(255);
		assertInvalidKey(submit(companyId, draftWithRevision(companyId), latin256));
	}

	@Test
	@DisplayName("방화벽을 통과하는 UTF-8 비ASCII(é = C3 A9)는 바이트마다 한 글자로 읽혀 다른 글자(Ã©)로 저장된다")
	void utf8NonAsciiIsReadPerByte() throws Exception {
		UUID companyId = insertCompany();

		assertThat(submit(companyId, draftWithRevision(companyId), "é".getBytes(StandardCharsets.UTF_8)).status())
			.isEqualTo(201);
		assertThat(storedKeys(companyId)).containsExactly("Ã©");
	}

	private void assertInvalidKey(Response response) {
		assertThat(response.status()).isEqualTo(400);
		assertThat((String) JsonPath.read(response.body(), "$.error.code")).isEqualTo("INVALID_INPUT");
		List<String> fields = JsonPath.read(response.body(), "$.error.details.fields[*].field");
		assertThat(fields).containsExactly(IdempotencyService.HEADER);
	}

	private Response submit(UUID companyId, UUID draftId, byte[] keyBytes) throws Exception {
		ByteArrayOutputStream request = new ByteArrayOutputStream();
		request.writeBytes(("POST /api/v1/product-drafts/" + draftId + "/submit HTTP/1.0\r\n" + "Host: localhost\r\n"
				+ "Authorization: Bearer " + this.tokens.issueAccessToken(companyId, AccountRole.COMPANY) + "\r\n"
				+ "Content-Length: 0\r\n" + IdempotencyService.HEADER + ":")
			.getBytes(StandardCharsets.US_ASCII));
		request.writeBytes(keyBytes);
		request.writeBytes("\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
		try (Socket socket = new Socket("localhost", this.port)) {
			OutputStream out = socket.getOutputStream();
			out.write(request.toByteArray());
			out.flush();
			String raw = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			int status = Integer.parseInt(raw.substring(raw.indexOf(' ') + 1, raw.indexOf(' ') + 4));
			return new Response(status, raw.substring(raw.indexOf("\r\n\r\n") + 4));
		}
	}

	private static byte[] ascii(String value) {
		return value.getBytes(StandardCharsets.US_ASCII);
	}

	private List<String> storedKeys(UUID companyId) {
		return this.jdbc.queryForList("select \"idempotencyKey\" from \"idempotencyRecord\" where \"accountId\" = ?",
				String.class, companyId);
	}

	private int reviewsOf(UUID draftId) {
		return this.jdbc.queryForObject("select count(*) from \"productReview\" where \"productDraftId\" = ?",
				Integer.class, draftId);
	}

	private UUID insertCompany() {
		String loginId = "co_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String bizRegNo = String.valueOf(ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L));
		return this.jdbc.queryForObject("""
				insert into company (name, "bizRegNo", "loginId", "passwordHash") values ('가온식품', ?, ?, 'unused')
				returning id
				""", UUID.class, bizRegNo, loginId);
	}

	private UUID draftWithRevision(UUID companyId) {
		int top = insertCategory(1, null);
		int leaf = insertCategory(3, insertCategory(2, top));
		UUID imageId = this.jdbc.queryForObject("""
				insert into "productImage" ("companyId", "imageType", "storageKey", "mimeType", "byteSize")
				values (?, 'upload', ?, 'image/png', 1024) returning id
				""", UUID.class, companyId, "images/" + UUID.randomUUID() + ".png");
		UUID draftId = this.jdbc.queryForObject("""
				insert into "productDraft" ("companyId", "entryPath") values (?, 'direct') returning id
				""", UUID.class, companyId);
		UUID revisionId = this.jdbc.queryForObject("""
				insert into "productRevision"
				  ("productDraftId", "revisionNo", name, "categoryId", price, "unitLabel", "totalAmount", "amountUnit", "keyFeatures", description,
				   "mainProductImageId")
				values (?, 1, '그래놀라바', ?, 3000, '120g', 600, 'g', '간편 조리', '설명', ?) returning id
				""", UUID.class, draftId, leaf, imageId);
		this.jdbc.update("update \"productDraft\" set \"latestProductRevisionId\" = ? where id = ?", revisionId,
				draftId);
		return draftId;
	}

	private int insertCategory(int depth, Integer parentId) {
		return this.jdbc.queryForObject("""
				insert into category (depth, "parentCategoryId", name, "naverCategoryCode") values (?, ?, ?, 'T-' || gen_random_uuid()) returning id
				""", Integer.class, depth, parentId, "카테고리-" + UUID.randomUUID());
	}

	private record Response(int status, String body) {
	}

}
