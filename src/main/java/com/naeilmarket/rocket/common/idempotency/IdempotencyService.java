package com.naeilmarket.rocket.common.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.common.persistence.UniqueConstraints;
import com.naeilmarket.rocket.common.security.AuthenticatedAccount;

/**
 * {@code Idempotency-Key} 헤더로 쓰기 요청의 중복 실행을 막는다(공통 ADR-012, API 명세서 §3, ADR
 * 2026-10-29-product-review-submit-approve). 진열 요청과 가상 주문이 함께 쓴다.
 *
 * <p>
 * 쓰는 방법(진열 요청 {@code ProductReviewService.submit}의 실제 순서):
 * <ol>
 * <li>트랜잭션을 연다. 업무 행 잠금이 필요하면 여기서 잡는다(예: 등록 건 {@code SELECT … FOR UPDATE}).</li>
 * <li>자원 조회·소유 확인(404·403)을 한다. 헤더 검사가 소유 확인보다 앞서면 다른 기업의 등록 건이 있는지 응답으로
 * 드러난다.</li>
 * <li>{@link #requireKey(Supplier)}로 헤더를 읽고 검사한다(400 {@code INVALID_INPUT}, fields {@code Idempotency-Key}).
 * 컨트롤러는 {@code @RequestHeader} 대신 {@link #header}를 넘긴다.</li>
 * <li>같은 트랜잭션에서 {@link #execute}를 부른다. 같은 계정·종류·키의 기록이 있으면 작업을 실행하지 않고 처음 만든 자원
 * ID를 돌려준다({@link Outcome#replayed()} true). 없으면 작업(업무 조건 검사·생성)을 실행하고 그 결과를 같은 트랜잭션에서
 * 기록한다. 작업이 업무 오류로 실패하면 기록도 남지 않아, 같은 키로 다시 보내면 다시 실행한다.</li>
 * <li>재생이어도 응답은 현재 상태가 아니라 처음 응답과 같게 만든다.</li>
 * </ol>
 *
 * <p>
 * 같은 키로 동시에 들어온 요청은 트랜잭션 단위 advisory lock(계정·종류·키의 해시)으로 줄 세운다. 뒤의 요청은 앞의 요청이
 * 커밋할 때까지 기다린 뒤 그 기록을 읽어 재생하므로, 작업이 두 번 실행되지 않는다. UNIQUE 제약은 마지막 방어선이다.
 *
 * <p>
 * <b>잠금 순서 규칙: 업무 행 잠금은 {@link #execute} 전에 잡고, action 안에서는 기존 행을 새로 잠그지 않는다</b>
 * ({@code SELECT … FOR UPDATE}, 다른 요청이 고칠 수 있는 행의 UPDATE 등). 새 행 INSERT와 이미 잠근 행의 UPDATE는 괜찮다.
 * action 안에서 행을 잠그면, 그 행을 먼저 잠근 채 같은 키의 advisory lock을 기다리는 다른 요청과 서로 기다려 교착이 된다
 * (항상 "행 잠금 → advisory lock" 순서여야 한다).
 */
@Service
public class IdempotencyService {

	public static final String HEADER = "Idempotency-Key";

	/** 키 최대 길이(문자 수). DB CHECK와 같다. */
	public static final int MAX_KEY_LENGTH = 255;

	// V2 마이그레이션의 unique ("accountId", "requestType", "idempotencyKey")에 PostgreSQL이 붙인 이름
	static final String UNIQUE_CONSTRAINT = "idempotencyRecord_accountId_requestType_idempotencyKey_key";

	private final JdbcTemplate jdbc;

	public IdempotencyService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * 요청의 {@code Idempotency-Key} 헤더를 나중에 읽는 공급자. 컨트롤러는 헤더를 직접 받지 말고 이것을 서비스에 넘겨, 소유
	 * 확인(404·403) 뒤에 {@link #requireKey(Supplier)}로 읽게 한다. Spring Security 방화벽은 헤더 값을 읽는 순간 검사하므로,
	 * {@code @RequestHeader}로 받으면 거부된 값이 소유 확인보다 먼저, 그리고 500으로 나간다.
	 */
	public static Supplier<String> header(HttpServletRequest request) {
		return () -> request.getHeader(HEADER);
	}

	/**
	 * 헤더를 읽어 검사한다. Spring Security 방화벽(StrictHttpFirewall)이 거부하는 값(제어 문자 포함)은 400으로 바꾼다.
	 * Tomcat은 헤더 바이트를 ISO-8859-1(한 바이트 = 한 글자)로 읽어서, UTF-8 한글 등은 대부분 제어 문자(U+0080~U+009F)가
	 * 섞여 여기서 거부된다.
	 * @throws BusinessException 헤더가 없거나 비었거나 255자를 넘거나 쓸 수 없는 문자가 있으면 400 {@code INVALID_INPUT}
	 */
	public static String requireKey(Supplier<String> header) {
		String rawKey;
		try {
			rawKey = header.get();
		}
		catch (RequestRejectedException ex) {
			// 값은 응답·로그에 남기지 않는다.
			throw invalidKey(HEADER + "에 쓸 수 없는 문자가 있습니다. 영문·숫자·하이픈 같은 ASCII 문자로 보내 주세요.");
		}
		return requireKey(rawKey);
	}

	/**
	 * 헤더 값을 검사해 그대로 돌려준다. 실제 요청에서는 Tomcat이 값의 앞뒤 공백(스페이스·탭)을 잘라서 넘기므로 공백만 보낸
	 * 헤더는 빈 값이 된다. 여기서는 값을 바꾸지 않는다.
	 * <p>
	 * 길이는 글자 수로 센다. Tomcat이 헤더를 한 바이트당 한 글자(ISO-8859-1)로 읽으므로 실제 상한은 헤더 값 255바이트다.
	 * @throws BusinessException 헤더가 없거나 공백뿐이거나 255자를 넘으면 400 {@code INVALID_INPUT}
	 */
	public static String requireKey(String rawKey) {
		if (rawKey == null || rawKey.isBlank()) {
			throw invalidKey(HEADER + " 헤더를 보내 주세요.");
		}
		if (rawKey.codePointCount(0, rawKey.length()) > MAX_KEY_LENGTH) {
			throw invalidKey(HEADER + "는 " + MAX_KEY_LENGTH + "자 이하로 보내 주세요.");
		}
		return rawKey;
	}

	/**
	 * 요청 해시(SHA-256 hex). 요청 대상(경로의 자원 ID)과 본문처럼 "같은 요청인지"를 가르는 값을 순서대로 넘긴다.
	 * 같은 키로 해시가 다른 요청이 오면 {@link #execute}가 409로 거부한다.
	 */
	public static String hash(String... parts) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] bytes = String.join("\n", parts).getBytes(StandardCharsets.UTF_8);
			return HexFormat.of().formatHex(digest.digest(bytes));
		}
		catch (NoSuchAlgorithmException ex) {
			// 모든 JVM이 SHA-256을 제공해야 한다(Java SE 명세).
			throw new IllegalStateException("SHA-256 is not available", ex);
		}
	}

	/**
	 * 같은 계정·종류·키로 처리한 요청이 있으면 그 결과를, 없으면 {@code action}을 실행하고 결과를 기록한다. 호출한 쪽의
	 * 트랜잭션 안에서만 부른다. 작업과 기록이 함께 커밋되거나 함께 롤백되어야 하기 때문이다.
	 * @param key {@link #requireKey}로 검사한 키
	 * @param requestHash {@link #hash}로 만든 값
	 * @param action 실제 작업. 만든 자원의 ID를 돌려준다. 업무 오류는 그대로 던진다(기록하지 않음). 기존 행을 새로 잠그지
	 * 않는다(잠금 순서 규칙, 클래스 설명)
	 * @throws BusinessException 같은 키로 다른 요청(해시가 다름)을 보냈으면 409 {@code CONFLICT}(details 없음)
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Outcome execute(AuthenticatedAccount account, IdempotentRequestType type, String key, String requestHash,
			Supplier<UUID> action) {
		Objects.requireNonNull(account, "account");
		lock(account.id(), type, key);

		List<Map<String, Object>> previous = this.jdbc.queryForList("""
				select "requestHash", "resourceId" from "idempotencyRecord"
				where "accountId" = ? and "requestType" = ? and "idempotencyKey" = ?
				""", account.id(), type.code(), key);
		if (!previous.isEmpty()) {
			Map<String, Object> row = previous.get(0);
			if (!requestHash.equals(row.get("requestHash"))) {
				// 같은 키를 다른 대상·본문에 다시 썼다. 처음 결과를 돌려주면 클라이언트가 잘못된 결과를 믿게 된다.
				throw new BusinessException(ErrorCode.CONFLICT);
			}
			return new Outcome((UUID) row.get("resourceId"), true);
		}

		UUID resourceId = Objects.requireNonNull(action.get(), "resourceId");
		try {
			this.jdbc.update("""
					insert into "idempotencyRecord"
					  ("accountId", "accountRole", "requestType", "idempotencyKey", "requestHash", "resourceId")
					values (?, ?, ?, ?, ?, ?)
					""", account.id(), account.role().code(), type.code(), key, requestHash, resourceId);
		}
		catch (DataIntegrityViolationException ex) {
			// advisory lock으로 같은 키를 줄 세워 여기 오지 않아야 한다. 오더라도 두 번 실행된 결과를 커밋하지 않고 거부한다.
			if (UniqueConstraints.isViolated(ex, UNIQUE_CONSTRAINT)) {
				throw new BusinessException(ErrorCode.CONFLICT);
			}
			throw ex;
		}
		return new Outcome(resourceId, false);
	}

	/**
	 * 계정·종류·키 단위의 트랜잭션 advisory lock. 트랜잭션이 끝나면 풀린다. 해시가 겹친 다른 키는 잠깐 더 기다릴 뿐 결과는 같다.
	 */
	private void lock(UUID accountId, IdempotentRequestType type, String key) {
		this.jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))",
				(ResultSetExtractor<Void>) (rs) -> null, accountId + "\n" + type.code() + "\n" + key);
	}

	private static BusinessException invalidKey(String reason) {
		return new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
				Map.of("fields", List.of(Map.of("field", HEADER, "reason", reason))));
	}

	/**
	 * @param resourceId 이번에 만든 자원, 또는 처음 요청이 만든 자원
	 * @param replayed 처음 요청의 결과를 다시 돌려주는 경우 {@code true}
	 */
	public record Outcome(UUID resourceId, boolean replayed) {
	}

}
