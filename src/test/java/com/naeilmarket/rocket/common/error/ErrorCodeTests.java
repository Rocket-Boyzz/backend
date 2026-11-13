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
	@DisplayName("ROC-287: 월드컵 오류 코드의 상태와 화면에 보일 문장: 없는 월드컵 404, 후보 개수·후보 규칙 400")
	void worldCupCodes() {
		assertThat(ErrorCode.WORLD_CUP_NOT_FOUND.status()).isEqualTo(HttpStatus.NOT_FOUND);
		assertThat(ErrorCode.WORLD_CUP_CANDIDATE_COUNT.status()).isEqualTo(HttpStatus.BAD_REQUEST);
		assertThat(ErrorCode.WORLD_CUP_CANDIDATE_COUNT.message()).isEqualTo("후보를 8개 선택해 주세요.");
		assertThat(ErrorCode.INVALID_WORLD_CUP_CANDIDATE.status()).isEqualTo(HttpStatus.BAD_REQUEST);
		// 새 기능별 코드가 같은 상태의 공통 코드를 가리지 않는다.
		assertThat(ErrorCode.fromStatus(400)).isEqualTo(ErrorCode.INVALID_INPUT);
		assertThat(ErrorCode.fromStatus(404)).isEqualTo(ErrorCode.NOT_FOUND);
	}

	@Test
	@DisplayName("ROC-289: 닫힌 월드컵에 결과를 보내면 409 WORLD_CUP_CLOSED이고, 같은 상태의 공통 코드는 CONFLICT로 남는다")
	void worldCupClosedCode() {
		assertThat(ErrorCode.WORLD_CUP_CLOSED.status()).isEqualTo(HttpStatus.CONFLICT);
		assertThat(ErrorCode.WORLD_CUP_CLOSED.message()).isEqualTo("종료된 월드컵이라 결과를 저장할 수 없습니다.");
		assertThat(ErrorCode.fromStatus(409)).isEqualTo(ErrorCode.CONFLICT);
	}

	@Test
	@DisplayName("ROC-186: fromStatus(422)는 NO_DATA를 고르지 않고(Spring 예외의 422가 NO_DATA로 나가지 않게), 404는 공통 NOT_FOUND다")
	void fromStatusSkipsNoData() {
		assertThat(ErrorCode.fromStatus(422)).isNull();
		assertThat(ErrorCode.fromStatus(404)).isEqualTo(ErrorCode.NOT_FOUND);
	}

	@Test
	@DisplayName("ROC-303: 대표 이미지 생성 오류 코드 4개는 409·409·429·409이고 fromStatus는 같은 상태의 공통 코드를 그대로 고른다")
	void imageGenerationCodes() {
		assertThat(ErrorCode.IMAGE_GENERATION_LIMIT.status()).isEqualTo(HttpStatus.CONFLICT);
		assertThat(ErrorCode.IMAGE_INPUT_UNCHANGED.status()).isEqualTo(HttpStatus.CONFLICT);
		assertThat(ErrorCode.IMAGE_GENERATION_DAILY_LIMIT.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
		assertThat(ErrorCode.IMAGE_GENERATION_IN_PROGRESS.status()).isEqualTo(HttpStatus.CONFLICT);
		for (ErrorCode code : new ErrorCode[] { ErrorCode.IMAGE_GENERATION_LIMIT, ErrorCode.IMAGE_INPUT_UNCHANGED,
				ErrorCode.IMAGE_GENERATION_DAILY_LIMIT, ErrorCode.IMAGE_GENERATION_IN_PROGRESS }) {
			assertThat(code.message()).isNotBlank();
		}
		assertThat(ErrorCode.fromStatus(409)).isEqualTo(ErrorCode.CONFLICT);
		assertThat(ErrorCode.fromStatus(429)).isEqualTo(ErrorCode.TOO_MANY_REQUESTS);
	}

}
