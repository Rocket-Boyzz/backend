package com.naeilmarket.rocket.worldcup.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 월드컵 API가 경로·본문에서 받는 uuid의 형식 검사(기업 내리기·소비자 상세·결과 저장이 같은 규칙을 쓴다).
 * uuid 8-4-4-4-12 형식만 받는다(대소문자 무관). {@link UUID#fromString}은 "1-1-1-1-1" 같은 줄인 형식도 받아 다른 id로 바꾸므로
 * 자리를 직접 확인한다({@link WorldCupCreateRequest#isUuid}).
 */
final class WorldCupIds {

	private WorldCupIds() {
	}

	/** uuid 형식이면 그 값, 아니면(또는 {@code null}이면) {@code null}. */
	static UUID uuidOrNull(String value) {
		return (value != null && WorldCupCreateRequest.isUuid(value)) ? UUID.fromString(value) : null;
	}

	/**
	 * 경로의 월드컵 ID를 읽는다.
	 * @throws BusinessException 형식이 틀리면 400 {@code INVALID_INPUT}(fields {@code worldCupId})
	 */
	static UUID requireWorldCupId(String value) {
		UUID id = uuidOrNull(value);
		if (id == null) {
			throw new BusinessException(ErrorCode.INVALID_INPUT, ErrorCode.INVALID_INPUT.message(),
					Map.of("fields", List.of(Map.of("field", "worldCupId", "reason", "월드컵 ID 형식이 올바르지 않습니다."))));
		}
		return id;
	}

}
