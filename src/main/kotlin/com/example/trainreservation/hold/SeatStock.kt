package com.example.trainreservation.hold

import com.example.trainreservation.train.TrainRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.stereotype.Component

// 반환과 잔여 조회를 방식별 구현으로 바꿔 끼우는 자리다(ADR 0010). 확보와 되돌림은 방식마다 트랜잭션과의 관계가 달라 여기에 두지 않는다.
interface SeatStock {

	// 반환 전이에서 TransitionWriter가 호출자의 트랜잭션 안에서, 선점 행을 잠근 뒤에 부른다.
	fun release(hold: Hold)

	// 잔여 좌석 조회. null이면 열차가 없다.
	fun available(trainId: Long): Int?
}

// 비관적 락 방식과 조건부 UPDATE 방식이 함께 쓰는 구현이다. 판매 가능 수량을 열차 행에 둔다.
// 호출자의 트랜잭션 경계를 그대로 쓰려고 @Transactional을 달지 않는다.
// Redis 방식에서는 만들지 않는다(RedisSeatStock). @ConditionalOnProperty는 "이 값이 아닐 때"를 표현하지 못해 식으로 쓴다.
@Component
@ConditionalOnExpression("'\${reservation.hold-creation:pessimistic-lock}' != 'redis'")
class TrainRowSeatStock(
	private val trains: TrainRepository,
) : SeatStock {

	// 명세 8절: 선점 → 열차 순으로 잠근다. 선점 행은 호출자가 먼저 잠갔다.
	override fun release(hold: Hold) {
		val train = trains.findByIdForUpdate(hold.trainId)
			?: error("선점 ${hold.id}의 열차 ${hold.trainId}가 없다")
		train.availableSeats += hold.seats
	}

	override fun available(trainId: Long): Int? =
		trains.findById(trainId).map { it.availableSeats }.orElse(null)
}
