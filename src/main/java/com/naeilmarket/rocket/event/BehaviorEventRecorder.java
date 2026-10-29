package com.naeilmarket.rocket.event;

import java.util.List;

import com.naeilmarket.rocket.common.error.BusinessException;
import com.naeilmarket.rocket.common.error.ErrorCode;

/**
 * 행동 이벤트 묶음을 "behaviorEvent"에 추가한다. 행동 이벤트는 추가만 하고 고치지 않으며, 이벤트 id로 중복을 막는다
 * (FR-030, ADR-012·ADR-015). 묶음은 한 트랜잭션으로 저장하고, 거부할 때는 묶음 전체를 저장하지 않는다.
 *
 * <ul>
 * <li>새 id: 저장하고 {@link BehaviorEventRecordResult#saved()}에 담는다.</li>
 * <li>이미 저장된 id이고 내용이 같음: 저장하지 않고 {@link BehaviorEventRecordResult#duplicates()}에 담는다. 기존 행은
 * 그대로 둔다.</li>
 * <li>이미 저장된 id인데 내용이 다름: 거부한다. 비교하는 값은 eventType·productId·presentedPrice·occurredAt
 * (마이크로초)·quantity·virtualOrderId·consumerId다. 서버가 채우는 ageGroup·gender·categoryId·receivedAt은
 * 재전송 사이에 바뀔 수 있어 비교하지 않는다.</li>
 * </ul>
 * 같은 id가 동시에 들어와도 한 번만 저장되고 결과 분류가 맞다.
 *
 * <p>
 * 오류의 {@code details}에는 문제가 된 이벤트 id 목록을 {@value #EVENT_IDS_DETAIL} 키에 문자열 배열로 담는다.
 */
public interface BehaviorEventRecorder {

	/**
	 * 오류 {@code details}에서 문제가 된 이벤트 id 목록(문자열 배열)의 키.
	 */
	String EVENT_IDS_DETAIL = "eventIds";

	/**
	 * 행동 이벤트 묶음을 저장한다. 빈 묶음이면 아무것도 저장하지 않고 빈 결과를 돌려준다.
	 * @param events 필수값 검사와 서버 값 채우기를 마친 이벤트
	 * @return 새로 저장한 id와 중복으로 건너뛴 id
	 * @throws BusinessException {@link ErrorCode#INVALID_EVENT}(400): 한 묶음 안에 같은 id가 두 번 이상 있을 때.
	 * {@code details.eventIds}에 그 id를 담는다.
	 * @throws BusinessException {@link ErrorCode#EVENT_ID_CONFLICT}(409): 이미 저장된 id인데 내용이 다를 때.
	 * {@code details.eventIds}에 충돌한 id를 담는다.
	 */
	BehaviorEventRecordResult record(List<NewBehaviorEvent> events);

}
