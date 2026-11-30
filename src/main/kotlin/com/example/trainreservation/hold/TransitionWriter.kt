package com.example.trainreservation.hold

import com.example.trainreservation.payment.PaymentAttempt
import com.example.trainreservation.payment.Reservation
import com.example.trainreservation.payment.ReservationRepository
import com.example.trainreservation.train.TrainRepository
import org.springframework.stereotype.Component
import java.time.Clock

// decide가 정한 전이를 저장한다. 선점 쪽과 결제 쪽이 같은 반영 규칙을 쓰도록 한곳에 둔다.
// 호출자의 트랜잭션 안에서, 선점 행을 잠근 뒤에 부른다.
@Component
class TransitionWriter(
	private val trains: TrainRepository,
	private val reservations: ReservationRepository,
	private val clock: Clock,
) {

	// 명세 8절: 선점 상태, 결제 시도 상태, 재고, 예약을 한 트랜잭션에서 바꾼다. 선점 → 열차 순으로 잠근다.
	fun apply(hold: Hold, attempt: PaymentAttempt?, transition: TransitionDecision.Transition) {
		hold.status = transition.holdStatus
		transition.attemptStatus?.let { status ->
			checkNotNull(attempt) { "결제 시도 없이 시도 상태를 바꿀 수 없다: $transition" }.status = status
		}
		when (transition.stockEffect) {
			StockEffect.NONE -> Unit
			StockEffect.RELEASE -> {
				val train = trains.findByIdForUpdate(hold.trainId)
					?: error("선점 ${hold.id}의 열차 ${hold.trainId}가 없다")
				train.availableSeats += hold.seats
			}
			// 확정 수량은 CONFIRMED 선점의 합이라 열차 행에 따로 적지 않는다(명세 I1). 예약만 만든다(명세 I6).
			StockEffect.CONFIRM -> reservations.save(Reservation(holdId = hold.id!!, createdAt = clock.instant()))
		}
	}
}
