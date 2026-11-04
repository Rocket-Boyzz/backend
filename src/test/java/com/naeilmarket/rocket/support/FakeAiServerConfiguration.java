package com.naeilmarket.rocket.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * 가짜 AI 서버({@link FakeAiServer})를 쓰는 Spring 테스트용 설정. {@code rocket.ai.base-url}을 가짜 서버 주소로 바꾸고, 같은 서버를
 * 빈으로 내어 테스트가 응답을 정하고 받은 요청을 확인하게 한다.
 *
 * <p>
 * 서버는 JVM 하나에 하나만 띄워 이 설정을 쓰는 모든 컨텍스트(API 테스트·Cucumber)가 함께 쓴다. 컨텍스트가 캐시돼 닫히는 시점이 제각각이라
 * 컨텍스트 종료와 묶지 않고 JVM이 끝날 때 멈춘다. 테스트는 시작 전에 {@link FakeAiServer#reset()}을 부른다.
 *
 * <p>
 * 1차 분석(ROC-195)이 부르는 네이버 데이터랩·검색광고도 같은 방식의 가짜 서버({@link FakeNaverServer}) 하나로 가리키고, 테스트용 키 값(실제
 * 값이 아니다)을 넣는다. 키가 없을 때의 동작은 설정 객체를 직접 만드는 단위 테스트가 확인한다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class FakeAiServerConfiguration {

	private static final class Holder {

		static final FakeAiServer INSTANCE = start();

		private static FakeAiServer start() {
			FakeAiServer server = FakeAiServer.start();
			Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
			return server;
		}

	}

	private static final class NaverHolder {

		static final FakeNaverServer INSTANCE = start();

		private static FakeNaverServer start() {
			FakeNaverServer server = FakeNaverServer.start();
			Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
			return server;
		}

	}

	@Bean
	FakeNaverServer fakeNaverServer() {
		return NaverHolder.INSTANCE;
	}

	@Bean
	FakeAiServer fakeAiServer() {
		return Holder.INSTANCE;
	}

	@Bean
	DynamicPropertyRegistrar fakeAiServerProperties() {
		return (registry) -> {
			registry.add("rocket.ai.base-url", Holder.INSTANCE::baseUrl);
			registry.add("rocket.naver.datalab.base-url", NaverHolder.INSTANCE::baseUrl);
			registry.add("rocket.naver.datalab.client-id", () -> "test-datalab-id");
			registry.add("rocket.naver.datalab.client-secret", () -> "test-datalab-secret");
			registry.add("rocket.naver.searchad.base-url", NaverHolder.INSTANCE::baseUrl);
			registry.add("rocket.naver.searchad.customer-id", () -> "1234567");
			registry.add("rocket.naver.searchad.api-key", () -> "test-searchad-api-key");
			registry.add("rocket.naver.searchad.secret-key", () -> "test-searchad-secret");
		};
	}

}
