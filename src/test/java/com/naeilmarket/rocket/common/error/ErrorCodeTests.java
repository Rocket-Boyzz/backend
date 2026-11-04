package com.naeilmarket.rocket.common.error;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ROC-186: 인사이트가 더한 오류 코드. 상태가 같은 공통 코드가 없는 422는 {@link ErrorCode#fromStatus}가 기능별 코드를 고르지 않는다.
 */
class ErrorCodeTests {

	@Test
	@DisplayName("ROC-186: NO_DATA는 422, JOB_NOT_FOUND는 404이고 명세 문구를 쓴다")
	void insightCodes() {
		assertThat(ErrorCode.NO_DATA.status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
		assertThat(ErrorCode.NO_DATA.message()).isEqualTo("아직 수집된 반응이 없습니다.");
		assertThat(ErrorCode.JOB_NOT_FOUND.status()).isEqualTo(HttpStatus.NOT_FOUND);
	}

	@Test
	@DisplayName("ROC-186: fromStatus(422)는 NO_DATA를 고르지 않고(Spring 예외의 422가 NO_DATA로 나가지 않게), 404는 공통 NOT_FOUND다")
	void fromStatusSkipsNoData() {
		assertThat(ErrorCode.fromStatus(422)).isNull();
		assertThat(ErrorCode.fromStatus(404)).isEqualTo(ErrorCode.NOT_FOUND);
	}

}
