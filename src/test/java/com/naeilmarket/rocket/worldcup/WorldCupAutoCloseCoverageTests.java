package com.naeilmarket.rocket.worldcup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-299 구조 테스트: 상품을 내리는(hidden으로 바꾸는) 코드가 {@code CompanyProductService} 한 곳에만 있고, 그곳이
 * {@code WorldCupAutoClose}를 부르는지 {@code src/main/java}를 훑어 확인한다. 새 경로를 만들면 이 테스트가 실패해 월드컵 자동 닫기를
 * 잊지 않게 한다. 소스 문자열 검색이라 주석·javadoc 줄은 건너뛰고, 우회하는 코드(리플렉션 등)까지 막지는 못한다.
 */
class WorldCupAutoCloseCoverageTests {

	private static final Path MAIN_JAVA = Path.of("src", "main", "java");

	private static final String ALLOWED_CALLER = "CompanyProductService.java";

	/** 서비스의 {@code hide}를 그대로 부르기만 하는 컨트롤러. 상품을 직접 고치지 않는다. */
	private static final String ALLOWED_DELEGATE = "CompanyProductController.java";

	private static final String ENTITY = "Product.java";

	private static final Pattern HIDE_CALL = Pattern.compile("\\.hide\\(");

	/** {@code update product set …}(따옴표 유무·대소문자 무시). 상품 행을 SQL로 고치는 곳. */
	private static final Pattern PRODUCT_UPDATE_SQL = Pattern.compile("(?i)\\bupdate\\s+\"?product\"?\\s+set\\b");

	/** {@code status = STATUS_HIDDEN} 대입({@code equals} 비교는 해당 없음). */
	private static final Pattern STATUS_ASSIGN_HIDDEN = Pattern.compile("\\bstatus\\s*=\\s*(Product\\.)?STATUS_HIDDEN\\b");

	private static final String REMINDER = "상품을 내리는 새 경로를 만들었다면 같은 트랜잭션에서 WorldCupAutoClose.closeOpenContaining(productId)를 "
			+ "불러 그 상품이 든 진행 중 월드컵을 닫아야 한다(ROC-299, docs/adr/2026-11-12-world-cup-auto-close.md). "
			+ "부르도록 고쳤다면 이 테스트의 허용 목록에 그 파일을 더한다.";

	@Test
	@DisplayName("ROC-299: .hide( 호출은 CompanyProductService와 그것을 부르는 CompanyProductController뿐이다")
	void onlyCompanyProductServiceCallsHide() throws IOException {
		assertThat(offenders(HIDE_CALL, ALLOWED_CALLER, ALLOWED_DELEGATE)).as(REMINDER).isEmpty();
	}

	@Test
	@DisplayName("ROC-299: product 행을 SQL로 고치는 코드와 status를 hidden으로 대입하는 코드는 없거나 Product·CompanyProductService뿐이다")
	void noOtherCodeMakesProductHidden() throws IOException {
		assertThat(offenders(PRODUCT_UPDATE_SQL, ALLOWED_CALLER)).as(REMINDER).isEmpty();
		assertThat(offenders(STATUS_ASSIGN_HIDDEN, ENTITY)).as(REMINDER).isEmpty();
	}

	@Test
	@DisplayName("ROC-299: 상품을 내리는 CompanyProductService는 WorldCupAutoClose.closeOpenContaining을 부른다")
	void companyProductServiceClosesWorldCups() throws IOException {
		Path service = find(ALLOWED_CALLER);

		assertThat(codeLines(service)).as(REMINDER).anyMatch((line) -> line.contains("closeOpenContaining("));
	}

	/** 패턴이 코드 줄에 나오는 파일(허용 파일들 제외)을 {@code 파일:줄} 목록으로 돌려준다. */
	private static List<String> offenders(Pattern pattern, String... allowedFiles) throws IOException {
		List<String> found = new ArrayList<>();
		try (Stream<Path> files = Files.walk(MAIN_JAVA)) {
			for (Path file : files.filter((path) -> path.toString().endsWith(".java")).toList()) {
				if (List.of(allowedFiles).contains(file.getFileName().toString())) {
					continue;
				}
				List<String> lines = codeLines(file);
				for (int i = 0; i < lines.size(); i++) {
					if (pattern.matcher(lines.get(i)).find()) {
						found.add(MAIN_JAVA.relativize(file) + ":" + (i + 1) + " " + lines.get(i).strip());
					}
				}
			}
		}
		return found;
	}

	private static Path find(String fileName) throws IOException {
		try (Stream<Path> files = Files.walk(MAIN_JAVA)) {
			return files.filter((path) -> path.getFileName().toString().equals(fileName)).findFirst().orElseThrow();
		}
	}

	/** 파일의 줄 중 주석·javadoc 줄({@code //}, {@code /*}, {@code *}로 시작)을 빈 줄로 바꾼 목록. 줄 번호는 유지된다. */
	private static List<String> codeLines(Path file) throws IOException {
		return Files.readAllLines(file).stream().map((line) -> {
			String stripped = line.strip();
			boolean comment = stripped.startsWith("//") || stripped.startsWith("/*") || stripped.startsWith("*");
			return comment ? "" : line;
		}).toList();
	}

}
