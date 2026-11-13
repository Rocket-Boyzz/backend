package com.naeilmarket.rocket.event.dto;

import java.util.List;
import java.util.UUID;

import com.naeilmarket.rocket.event.persistence.BehaviorEventRecordResult;
import com.naeilmarket.rocket.event.persistence.BehaviorEventRecorder;

/**
 * 202 응답. 저장 결과({@link BehaviorEventRecorder})를 그대로 싣는다.
 */
public record EventBatchResponse(List<UUID> saved, List<UUID> duplicates) {

	public static EventBatchResponse from(BehaviorEventRecordResult result) {
		return new EventBatchResponse(result.saved(), result.duplicates());
	}

}
