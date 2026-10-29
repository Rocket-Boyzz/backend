package com.naeilmarket.rocket.contentcheck.config;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import com.naeilmarket.rocket.contentcheck.service.BannedTermMatcher;

/**
 * 금지어 목록 파일을 기동 때 한 번 읽어 {@link BannedTermMatcher}를 만든다.
 *
 * <p>
 * 목록 파일이 없으면 기동하지 않는다(검사 없이 진열 요청이 통과하지 않게). 파일은 있지만 금지어가 하나도 없으면 모든 검사가 pass이고, 기동
 * 때 WARN 로그를 한 번 남긴다. 목록을 바꾸면 다시 기동해야 반영된다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ContentCheckProperties.class)
public class ContentCheckConfig {

	private static final Logger logger = LoggerFactory.getLogger(ContentCheckConfig.class);

	@Bean
	BannedTermMatcher bannedTermMatcher(ContentCheckProperties properties, ResourceLoader resourceLoader) {
		String location = properties.bannedTermsLocation();
		Resource resource = resourceLoader.getResource(location);
		if (!resource.exists()) {
			throw new IllegalStateException("banned terms file not found: rocket.content-check.banned-terms-location="
					+ location);
		}
		BannedTermMatcher matcher = BannedTermMatcher.fromLines(readLines(resource, location));
		if (matcher.isEmpty()) {
			logger.warn("금지어 목록이 비어 있어 모든 문구 검사를 pass로 처리합니다. location={}", location);
		}
		else {
			logger.info("금지어 {}개를 읽었습니다. location={}", matcher.terms().size(), location);
		}
		return matcher;
	}

	private static List<String> readLines(Resource resource, String location) {
		try (BufferedReader reader = new BufferedReader(
				new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
			return reader.lines().toList();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("cannot read banned terms file: " + location, ex);
		}
	}

}
