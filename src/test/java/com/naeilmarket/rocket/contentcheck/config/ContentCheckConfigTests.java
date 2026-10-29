package com.naeilmarket.rocket.contentcheck.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

import com.naeilmarket.rocket.contentcheck.service.BannedTermMatcher;

/**
 * 금지어 목록 위치 설정({@code rocket.content-check.banned-terms-location})과 기동 규칙을 확인한다.
 */
@ExtendWith(OutputCaptureExtension.class)
class ContentCheckConfigTests {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(ContentCheckConfig.class);

	@Test
	@DisplayName("위치를 설정하지 않으면 기본 예시 목록(classpath:content-check/banned-terms.txt)을 읽는다")
	void defaultLocation() {
		this.runner.run((context) -> {
			assertThat(context).hasNotFailed();
			assertThat(context.getBean(ContentCheckProperties.class).bannedTermsLocation())
				.isEqualTo(ContentCheckProperties.DEFAULT_BANNED_TERMS_LOCATION);
			assertThat(context.getBean(BannedTermMatcher.class).terms()).contains("신라면", "농심", "cj");
		});
	}

	@Test
	@DisplayName("위치 설정을 바꾸면 그 목록(테스트 리소스)을 쓴다")
	void customLocation() {
		this.runner
			.withPropertyValues("rocket.content-check.banned-terms-location=classpath:content-check/test-banned-terms.txt")
			.run((context) -> {
				assertThat(context).hasNotFailed();
				BannedTermMatcher matcher = context.getBean(BannedTermMatcher.class);
				assertThat(matcher.terms()).containsExactly("신라면", "농심", "cj");
				assertThat(matcher.find("name", "오뚜기 진라면")).isEmpty();
			});
	}

	@Test
	@DisplayName("목록 파일이 없으면 기동하지 않고 오류에 설정 위치가 나온다")
	void failsWhenFileMissing() {
		this.runner.withPropertyValues("rocket.content-check.banned-terms-location=classpath:content-check/none.txt")
			.run((context) -> {
				assertThat(context).hasFailed();
				assertThat(context.getStartupFailure()).rootCause()
					.hasMessageContaining("banned terms file not found")
					.hasMessageContaining("classpath:content-check/none.txt");
			});
	}

	@Test
	@DisplayName("목록이 비어 있으면(주석만) 기동하고 모든 검사가 pass이며 WARN 로그를 한 번 남긴다")
	void emptyListWarnsOnce(CapturedOutput output) {
		this.runner
			.withPropertyValues(
					"rocket.content-check.banned-terms-location=classpath:content-check/empty-banned-terms.txt")
			.run((context) -> {
				assertThat(context).hasNotFailed();
				BannedTermMatcher matcher = context.getBean(BannedTermMatcher.class);
				assertThat(matcher.isEmpty()).isTrue();
				assertThat(matcher.find("name", "신라면")).isEmpty();
				assertThat(matcher.find("name", "농심")).isEmpty();
			});
		assertThat(output.getOut().split("금지어 목록이 비어 있어", -1)).hasSize(2);
	}

}
