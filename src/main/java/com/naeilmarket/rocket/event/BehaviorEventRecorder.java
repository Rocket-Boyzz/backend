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
 * <li>한 묶음 안에 같은 id가 여러 번 있음: 처음 나온 것만 저장 대상으로 삼고, 나머지는 반복된 횟수만큼
 * {@link BehaviorEventRecordResult#duplicates()}에 담는다. 처음 것이 이미 저장되어 있으면 처음 것도 duplicates다.</li>
 * </ul>
 * 같은 id가 동시에 들어와도 한 번만 저장되고 결과 분류가 맞다.
 *
 * <p>
 * 오류의 {@code details}에는 문제가 된 이벤트 id 목록을 {@value #EVENT_IDS_DETAIL} 키에 문자열 배열로 담는다.
 *
 * <p>
 * 부르는 쪽 조건:
 * <ul>
 * <li>격리 수준: 동시 중복 판정은 READ COMMITTED(PostgreSQL 기본값)를 전제로 한다. 다른 트랜잭션이 막 커밋한 행을
 * 다시 읽어 비교하기 때문이다.</li>
 * <li>전파: REQUIRED라 바깥 트랜잭션이 있으면 합류한다. 거부하면 바깥 트랜잭션도 rollback-only가 되고, 새로 넣은 행의
 * 잠금은 바깥 트랜잭션이 끝날 때까지 유지되어 같은 id를 보낸 다른 요청이 그동안 기다린다.</li>
 * <li>DB 제약: 외래 키(consumerId·productId·categoryId·virtualOrderId)와 CHECK(presentedPrice &gt; 0, quantity
 * 1~99, virtual_purchase일 때만 quantity·virtualOrderId가 있음)는 검사하지 않는다. 어기면 업무 오류가 아니라
 * {@link org.springframework.dao.DataIntegrityViolationException}이 난다. 상품·카테고리·가상 주문이 있는지는 부르는
 * 쪽이 먼저 확인한다.</li>
 * <li>소유: virtualOrderId가 그 소비자의 주문인지도 부르는 쪽이 확인한다.</li>
 * </ul>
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
	 * @throws BusinessException {@link ErrorCode#EVENT_ID_CONFLICT}(409): 이미 저장된 id인데 내용이 다를 때.
	 * {@code details.eventIds}에 충돌한 id를 담는다.
	 */
	BehaviorEventRecordResult record(List<NewBehaviorEvent> events);

}
