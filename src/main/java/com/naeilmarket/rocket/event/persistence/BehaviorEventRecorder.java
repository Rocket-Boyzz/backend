package com.naeilmarket.rocket.event.persistence;

import java.time.Instant;
import java.util.List;

import com.naeilmarket.rocket.common.error.ErrorCode;
import com.naeilmarket.rocket.event.entity.NewBehaviorEvent;

/**
 * 행동 이벤트 묶음을 "behaviorEvent"에 추가한다. 행동 이벤트는 추가만 하고 고치지 않으며, 이벤트 id로 중복을 막는다
 * (FR-030, ADR-012·ADR-015). 묶음은 한 트랜잭션으로 저장한다.
 *
 * <ul>
 * <li>새 id: 저장하고 {@link BehaviorEventRecordResult#saved()}에 담는다.</li>
 * <li>이미 저장된 id: 내용을 비교하지 않고 저장하지 않으며 {@link BehaviorEventRecordResult#duplicates()}에 담는다.
 * 발생 시각이나 소비자가 달라도 같고, 기존 행은 처음 값 그대로 둔다(TC-EVT-003).</li>
 * <li>한 묶음 안에 같은 id가 여러 번 있음: 처음 나온 것만 저장 대상으로 삼고, 나머지는 반복된 횟수만큼
 * {@link BehaviorEventRecordResult#duplicates()}에 담는다. 처음 것이 이미 저장되어 있으면 처음 것도 duplicates다.</li>
 * </ul>
 * 같은 id가 동시에 들어와도 한 번만 저장된다. 이 저장기는 업무 오류({@code BusinessException})를 던지지 않는다.
 *
 * <p>
 * 부르는 쪽 조건:
 * <ul>
 * <li>격리 수준: READ COMMITTED(PostgreSQL 기본값)에서 불러야 한다. REPEATABLE READ 이상에서는 같은 id가 다른
 * 트랜잭션에서 동시에 커밋되면 중복으로 건너뛰지 않고 직렬화 실패(could not serialize access due to concurrent
 * update)가 난다.</li>
 * <li>전파: REQUIRED라 바깥 트랜잭션이 있으면 합류한다. 저장 중 예외가 나면 바깥 트랜잭션도 rollback-only가 되고,
 * 새로 넣은 행의 잠금은 바깥 트랜잭션이 끝날 때까지 유지되어 같은 id를 보낸 다른 요청이 그동안 기다린다.</li>
 * <li>DB 제약: 외래 키(consumerId·productId·categoryId·virtualOrderId)와 CHECK(presentedPrice &gt; 0, quantity
 * 1~99, virtual_purchase일 때만 quantity·virtualOrderId가 있음)는 검사하지 않는다. 어기면 업무 오류가 아니라
 * {@link org.springframework.dao.DataIntegrityViolationException}이 난다. 상품·카테고리·가상 주문이 있는지는 부르는
 * 쪽이 먼저 확인한다.</li>
 * <li>소유: virtualOrderId가 그 소비자의 주문인지도 부르는 쪽이 확인한다.</li>
 * </ul>
 */
public interface BehaviorEventRecorder {

	/**
	 * {@link ErrorCode#INVALID_EVENT} 등 행동 이벤트 오류의 {@code details}에서 문제가 된 이벤트 id 목록(문자열 배열)의
	 * 키. 부르는 쪽이 필수값 검사 오류를 낼 때 쓴다.
	 */
	String EVENT_IDS_DETAIL = "eventIds";

	/**
	 * 행동 이벤트 묶음을 저장한다. 빈 묶음이면 아무것도 저장하지 않고 빈 결과를 돌려준다.
	 * @param events 필수값 검사와 서버 값 채우기를 마친 이벤트
	 * @return 새로 저장한 id와 중복으로 건너뛴 id(각각 요청 순서)
	 */
	BehaviorEventRecordResult record(List<NewBehaviorEvent> events);

	/**
	 * 행동 이벤트 묶음을 지정한 수신 시각으로 저장한다. 서버가 수신 시각을 정하는 경우에 쓴다. 예를 들어 가상 주문의 구매
	 * 이벤트(virtual_purchase)는 receivedAt이 주문 createdAt과 같아야 한다(공통 ADR-028 결정 3). 브라우저가 보낸 이벤트는
	 * {@link #record(List)}로 저장해 DB 기본값 {@code now()}를 쓴다.
	 *
	 * <p>
	 * 묶음의 모든 이벤트에 같은 receivedAt을 넣고, occurredAt처럼 timestamptz 정밀도(마이크로초)로 잘라 저장한다. 중복 판정과
	 * 부르는 쪽 조건은 {@link #record(List)}와 같고, 이미 저장된 id의 receivedAt은 처음 값 그대로다.
	 * @param events 필수값 검사와 서버 값 채우기를 마친 이벤트
	 * @param receivedAt 저장할 수신 시각. {@code null}이면 {@link NullPointerException}
	 * @return 새로 저장한 id와 중복으로 건너뛴 id(각각 요청 순서)
	 */
	BehaviorEventRecordResult record(List<NewBehaviorEvent> events, Instant receivedAt);

}
