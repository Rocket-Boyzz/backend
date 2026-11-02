package com.naeilmarket.rocket.consumer.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.naeilmarket.rocket.TestcontainersConfiguration;
import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.consumer.entity.Consumer;
import com.naeilmarket.rocket.consumer.persistence.ConsumerIdentityRepository;
import com.naeilmarket.rocket.consumer.persistence.ConsumerRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;

/**
 * 소비자 가입 서비스를 PostgreSQL 17(Testcontainers)에 실제로 저장하며 확인한다.
 * 테스트끼리 같은 DB를 쓰므로 닉네임·providerUid는 매번 새로 만든다.
 * 리포지토리 spy는 기본적으로 실제 동작을 그대로 하고, 동시 가입을 흉내 낼 때만 사전 중복 확인을 건너뛰게 한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ConsumerSignupServiceTests {

	@Autowired
	private ConsumerSignupService service;

	@Autowired
	private JdbcTemplate jdbc;

	@MockitoSpyBean
	private ConsumerRepository consumers;

	@MockitoSpyBean
	private ConsumerIdentityRepository identities;

	@ParameterizedTest
	@ValueSource(strings = { "10대", "20대", "30대", "40대", "50대+" })
	@DisplayName("ROC-165: 연령대 5구간 각각 저장된다")
	void savesEveryAgeGroup(String ageGroup) {
		String nickname = uniqueNickname();

		Consumer consumer = this.service.signUp("kakao", uniqueUid(), nickname, ageGroup, "여");

		Map<String, Object> row = this.jdbc.queryForMap(
				"select nickname, \"ageGroup\", gender, status, \"createdAt\" from consumer where id = ?",
				consumer.getId());
		assertThat(row).containsEntry("nickname", nickname)
			.containsEntry("ageGroup", ageGroup)
			.containsEntry("gender", "여")
			.containsEntry("status", "active");
		assertThat(row.get("createdAt")).isNotNull();
		assertThat(consumer.getAgeGroup().label()).isEqualTo(ageGroup);
	}

	@ParameterizedTest
	@ValueSource(strings = { "kakao", "naver", "google" })
	@DisplayName("consumer와 consumerIdentity가 함께 만들어지고 서로 연결된다")
	void createsConsumerWithIdentity(String provider) {
		String uid = uniqueUid();

		Consumer consumer = this.service.signUp(provider, uid, uniqueNickname(), "30대", "남");

		List<Map<String, Object>> identityRows = this.jdbc.queryForList(
				"select provider, \"providerUid\" from \"consumerIdentity\" where \"consumerId\" = ?", consumer.getId());
		assertThat(identityRows).singleElement()
			.satisfies((row) -> assertThat(row).containsEntry("provider", provider).containsEntry("providerUid", uid));
	}

	@Test
	@DisplayName("닉네임 앞뒤 공백은 빼고 저장한다")
	void stripsNickname() {
		String nickname = uniqueNickname();

		Consumer consumer = this.service.signUp("kakao", uniqueUid(), "  " + nickname + " ", "20대", "여");

		assertThat(consumer.getNickname()).isEqualTo(nickname);
		assertThat(this.jdbc.queryForObject("select nickname from consumer where id = ?", String.class,
				consumer.getId()))
			.isEqualTo(nickname);
	}

	@ParameterizedTest
	@MethodSource("missingProfiles")
	@DisplayName("연령대나 성별이 없으면 PROFILE_REQUIRED로 거부하고 수집 목적을 안내한다")
	void rejectsMissingProfile(String ageGroup, String gender) {
		String nickname = uniqueNickname();

		assertThatThrownBy(() -> this.service.signUp("kakao", uniqueUid(), nickname, ageGroup, gender))
			.isInstanceOfSatisfying(BusinessException.class, (ex) -> {
				assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PROFILE_REQUIRED);
				assertThat(ex.getMessage()).contains("집계 단위로만 사용");
			});
		assertNoConsumer(nickname);
	}

	static List<Arguments> missingProfiles() {
		return List.of(Arguments.of(null, "여"), Arguments.of("20대", null), Arguments.of(null, null),
				Arguments.of("", "여"), Arguments.of("20대", " "));
	}

	@ParameterizedTest
	@MethodSource("invalidProfiles")
	@DisplayName("허용 값이 아닌 연령대·성별은 INVALID_PROFILE_VALUE로 거부한다")
	void rejectsInvalidProfileValue(String ageGroup, String gender) {
		String nickname = uniqueNickname();

		assertThatThrownBy(() -> this.service.signUp("kakao", uniqueUid(), nickname, ageGroup, gender))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_PROFILE_VALUE));
		assertNoConsumer(nickname);
	}

	static List<Arguments> invalidProfiles() {
		// ROC-165: 50대·60세 이상은 6구간 시절 값이라 이제 거부한다(공통 ADR-027)
		return List.of(Arguments.of("50대", "여"), Arguments.of("60세 이상", "남"), Arguments.of("50대 이상", "여"),
				Arguments.of("60대", "남"), Arguments.of("20대", "기타"), Arguments.of("20대", "female"));
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "   " })
	@DisplayName("닉네임이 비었으면 INVALID_INPUT과 nickname 필드로 거부한다")
	void rejectsBlankNickname(String nickname) {
		assertThatThrownBy(() -> this.service.signUp("kakao", uniqueUid(), nickname, "20대", "여"))
			.isInstanceOfSatisfying(BusinessException.class, (ex) -> {
				assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
				assertThat(ex.getDetails()).containsKey("fields");
				assertThat(ex.getDetails().get("fields").toString()).contains("nickname");
			});
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "apple", "KAKAO" })
	@DisplayName("지원하지 않는 제공자는 UNSUPPORTED_PROVIDER로 거부한다")
	void rejectsUnsupportedProvider(String provider) {
		String nickname = uniqueNickname();

		assertThatThrownBy(() -> this.service.signUp(provider, uniqueUid(), nickname, "20대", "여"))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.UNSUPPORTED_PROVIDER));
		assertNoConsumer(nickname);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "  " })
	@DisplayName("providerUid가 비었으면 입력 오류가 아니라 서버 내부 오류(IllegalArgumentException)로 본다")
	void rejectsBlankProviderUidAsServerError(String providerUid) {
		String nickname = uniqueNickname();

		assertThatThrownBy(() -> this.service.signUp("kakao", providerUid, nickname, "20대", "여"))
			.isExactlyInstanceOf(IllegalArgumentException.class)
			.hasMessage("providerUid must not be blank");
		assertNoConsumer(nickname);
	}

	@Test
	@DisplayName("연령대·성별 누락은 닉네임 공백보다 먼저 PROFILE_REQUIRED로 알린다")
	void reportsMissingProfileBeforeBlankNickname() {
		assertThatThrownBy(() -> this.service.signUp("kakao", uniqueUid(), " ", null, "여"))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PROFILE_REQUIRED));
	}

	@Test
	@DisplayName("허용 값이 아닌 연령대·성별은 닉네임 공백보다 먼저 INVALID_PROFILE_VALUE로 알린다")
	void reportsInvalidProfileBeforeBlankNickname() {
		assertThatThrownBy(() -> this.service.signUp("kakao", uniqueUid(), "", "60세 이상", "여"))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_PROFILE_VALUE));
	}

	@Test
	@DisplayName("제공자 확인이 프로필 검사보다 먼저다")
	void reportsUnsupportedProviderFirst() {
		assertThatThrownBy(() -> this.service.signUp("apple", uniqueUid(), "", null, null))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.UNSUPPORTED_PROVIDER));
	}

	@Test
	@DisplayName("이미 쓰는 닉네임은 NICKNAME_TAKEN으로 거부한다")
	void rejectsTakenNickname() {
		String nickname = uniqueNickname();
		this.service.signUp("kakao", uniqueUid(), nickname, "20대", "여");
		String otherUid = uniqueUid();

		assertThatThrownBy(() -> this.service.signUp("naver", otherUid, nickname, "30대", "남"))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NICKNAME_TAKEN));
		assertNoIdentity("naver", otherUid);
	}

	@Test
	@DisplayName("사전 확인 뒤 동시에 같은 닉네임이 저장되어도 DB 제약 위반을 NICKNAME_TAKEN으로 바꾼다")
	void translatesNicknameUniqueViolation() {
		String nickname = uniqueNickname();
		this.service.signUp("kakao", uniqueUid(), nickname, "20대", "여");
		doReturn(false).when(this.consumers).existsByNickname(anyString());
		clearInvocations(this.consumers);
		String otherUid = uniqueUid();

		assertThatThrownBy(() -> this.service.signUp("google", otherUid, nickname, "40대", "남"))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NICKNAME_TAKEN));
		// 사전 확인이 아니라 DB 제약에서 걸렸는지 확인한다.
		verify(this.consumers).saveAndFlush(any());
		assertNoIdentity("google", otherUid);
	}

	@Test
	@DisplayName("같은 provider와 providerUid로 다시 가입하면 CONFLICT로 거부한다")
	void rejectsSameIdentity() {
		String uid = uniqueUid();
		this.service.signUp("kakao", uid, uniqueNickname(), "20대", "여");
		String nickname = uniqueNickname();

		assertThatThrownBy(() -> this.service.signUp("kakao", uid, nickname, "20대", "여"))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
		assertNoConsumer(nickname);
	}

	@Test
	@DisplayName("같은 providerUid라도 제공자가 다르면 따로 가입된다")
	void allowsSameUidForDifferentProvider() {
		String uid = uniqueUid();
		this.service.signUp("kakao", uid, uniqueNickname(), "20대", "여");

		Consumer consumer = this.service.signUp("naver", uid, uniqueNickname(), "20대", "여");

		assertThat(consumer.getId()).isNotNull();
	}

	@Test
	@DisplayName("consumerIdentity 저장이 실패하면 consumer도 남지 않는다")
	void rollsBackConsumerWhenIdentityFails() {
		String uid = uniqueUid();
		this.service.signUp("kakao", uid, uniqueNickname(), "20대", "여");
		// 사전 확인을 통과시켜 consumer 저장 뒤 consumerIdentity UNIQUE 제약에서 실패하게 한다.
		doReturn(false).when(this.identities).existsByProviderAndProviderUid(any(), anyString());
		clearInvocations(this.consumers, this.identities);
		String nickname = uniqueNickname();

		assertThatThrownBy(() -> this.service.signUp("kakao", uid, nickname, "20대", "여"))
			.isInstanceOfSatisfying(BusinessException.class,
					(ex) -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
		// consumer는 저장(flush)까지 됐다가 롤백되어야 한다.
		verify(this.consumers).saveAndFlush(any());
		verify(this.identities).saveAndFlush(any());
		assertNoConsumer(nickname);
		Integer identityCount = this.jdbc.queryForObject(
				"select count(*) from \"consumerIdentity\" where provider = 'kakao' and \"providerUid\" = ?",
				Integer.class, uid);
		assertThat(identityCount).isOne();
	}

	private void assertNoConsumer(String nickname) {
		Integer count = this.jdbc.queryForObject("select count(*) from consumer where nickname = ?", Integer.class,
				nickname);
		assertThat(count).isZero();
	}

	private void assertNoIdentity(String provider, String uid) {
		Integer count = this.jdbc.queryForObject(
				"select count(*) from \"consumerIdentity\" where provider = ? and \"providerUid\" = ?", Integer.class,
				provider, uid);
		assertThat(count).isZero();
	}

	private static String uniqueNickname() {
		return "소비자" + UUID.randomUUID().toString().substring(0, 8);
	}

	private static String uniqueUid() {
		return "uid-" + UUID.randomUUID();
	}

}
