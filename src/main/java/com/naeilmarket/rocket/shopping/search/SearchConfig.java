package com.naeilmarket.rocket.shopping.search;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

/**
 * 동의어 사전 파일({@value #SYNONYMS_LOCATION})을 기동 때 한 번 읽어 {@link SynonymDictionary}를 만든다(ROC-284).
 *
 * <p>
 * 파일이 없거나 형식이 틀리면(낱말 1개짜리 묶음, 1글자 낱말) 기동하지 않는다. 잘못된 사전으로 검색 결과가 조용히 달라지지 않게 한다. 사전을
 * 바꾸면 다시 기동해야 반영된다.
 */
@Configuration(proxyBeanMethods = false)
public class SearchConfig {

	static final String SYNONYMS_LOCATION = "search/synonyms.csv";

	private static final Logger logger = LoggerFactory.getLogger(SearchConfig.class);

	@Bean
	SynonymDictionary synonymDictionary() {
		Resource resource = new ClassPathResource(SYNONYMS_LOCATION);
		if (!resource.exists()) {
			throw new IllegalStateException("synonyms file not found: " + SYNONYMS_LOCATION);
		}
		SynonymDictionary dictionary = SynonymDictionary.fromLines(readLines(resource));
		logger.info("검색 동의어 묶음 {}개(낱말 {}개)를 읽었습니다. location={}", dictionary.groups().size(),
				dictionary.words().size(), SYNONYMS_LOCATION);
		return dictionary;
	}

	private static List<String> readLines(Resource resource) {
		try (BufferedReader reader = new BufferedReader(
				new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
			return reader.lines().toList();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("cannot read synonyms file: " + SYNONYMS_LOCATION, ex);
		}
	}

}
