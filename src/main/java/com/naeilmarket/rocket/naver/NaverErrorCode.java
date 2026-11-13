package com.naeilmarket.rocket.naver;

/**
 * 네이버 요청 하나가 실패한 이유. AI 서버 트렌드 해석 입력의 항목 {@code errorCode}(ai#72 {@code app/trends/schemas.py})와 같은 이름이다.
 * 요청 하나가 실패하면 그 요청으로 조회한 항목은 모두 같은 코드로 {@code failed}다.
 */
public enum NaverErrorCode {

	/** 응답 제한 시간({@code rocket.naver.read-timeout}) 안에 끝나지 않음. 연결 제한 시간 초과도 여기에 넣는다. */
	TIMEOUT,
	/** 401·403, 또는 키가 설정되지 않아 부르지 않음. */
	AUTH,
	/** 429(호출 한도 초과). */
	RATE_LIMITED,
	/** 그 밖의 오류: 5xx 등 다른 상태, 형식을 알 수 없는 응답, 연결 실패. */
	HTTP_ERROR

}
