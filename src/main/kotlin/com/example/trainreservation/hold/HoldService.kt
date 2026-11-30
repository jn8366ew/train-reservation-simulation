package com.example.trainreservation.hold

import com.example.trainreservation.train.TrainRepository
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration

// 명세 13절의 예시값이다. 실험하면서 바꿀 수 있게 설정으로 뺀다.
@ConfigurationProperties("reservation")
data class ReservationProperties(
	val holdDuration: Duration,
	val userSeatLimit: Int,
)

sealed interface HoldCreation {
	data class Created(val hold: Hold) : HoldCreation

	// 명세 5절: 재전송에는 기존 기록의 현재 상태를 돌려준다.
	data class Existing(val hold: Hold) : HoldCreation

	data class Rejected(val reason: HoldRejection) : HoldCreation
}

sealed interface HoldCancellation {
	data class Cancelled(val hold: Hold) : HoldCancellation

	// 명세 5절: 이미 취소된 선점을 다시 취소하면 아무것도 바뀌지 않는다.
	data class Unchanged(val hold: Hold) : HoldCancellation

	data class Rejected(val reason: CancelRejection) : HoldCancellation
}

enum class CancelRejection { HOLD_NOT_FOUND, NOT_OWNER, NOT_CANCELLABLE }

enum class HoldRejection {
	INVALID_SEATS,
	NOT_ENOUGH_SEATS,
	USER_LIMIT_EXCEEDED,
	REQUEST_KEY_CONFLICT,
	TRAIN_NOT_FOUND,
}

@Service
class HoldService(
	private val trains: TrainRepository,
	private val holds: HoldRepository,
	private val clock: Clock,
	private val properties: ReservationProperties,
	private val writer: TransitionWriter,
) {

	@Transactional
	fun create(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation {
		if (seats <= 0) return HoldCreation.Rejected(HoldRejection.INVALID_SEATS)

		// 명세 5절: 같은 사용자와 요청 키면 열차와 수량을 비교한다.
		val existing = holds.findByUserIdAndRequestKey(userId, requestKey)
		if (existing != null) {
			return if (existing.trainId == trainId && existing.seats == seats) HoldCreation.Existing(existing)
			else HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT)
		}

		// 명세 8절: 락을 얻은 뒤에 사용자 보유 합계와 잔여 수량을 읽는다. 락 전에 읽은 값은 쓰지 않는다.
		val train = trains.findByIdForUpdate(trainId)
			?: return HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND)
		val owned = holds.sumSeats(userId, trainId, SEAT_OWNING_STATUSES)
		if (owned + seats > properties.userSeatLimit) return HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED)
		if (train.availableSeats < seats) return HoldCreation.Rejected(HoldRejection.NOT_ENOUGH_SEATS)

		train.availableSeats -= seats
		val hold = Hold(
			trainId = trainId,
			userId = userId,
			seats = seats,
			status = HoldStatus.ACTIVE,
			expiresAt = clock.instant().plus(properties.holdDuration),
			requestKey = requestKey,
		)
		return HoldCreation.Created(holds.save(hold))
	}

	@Transactional
	fun cancel(userId: String, holdId: Long): HoldCancellation {
		val hold = holds.findByIdForUpdate(holdId)
			?: return HoldCancellation.Rejected(CancelRejection.HOLD_NOT_FOUND)
		// 명세 4절: 소유자가 아닌 사용자의 취소는 거절한다. decide에는 소유자가 없어 여기서 막는다.
		if (hold.userId != userId) return HoldCancellation.Rejected(CancelRejection.NOT_OWNER)

		return when (val decision = decideNow(hold, HoldEvent.Cancel)) {
			is TransitionDecision.Transition -> {
				writer.apply(hold, null, decision)
				HoldCancellation.Cancelled(hold)
			}
			TransitionDecision.NoChange -> HoldCancellation.Unchanged(hold)
			is TransitionDecision.Rejected -> HoldCancellation.Rejected(CancelRejection.NOT_CANCELLABLE)
		}
	}

	// 만료 작업이 선점마다 부른다. 선점 하나가 한 트랜잭션이다(명세 8절 H3 묶음).
	@Transactional
	fun expire(holdId: Long): Boolean {
		val hold = holds.findByIdForUpdate(holdId) ?: return false
		return when (val decision = decideNow(hold, HoldEvent.Expire)) {
			is TransitionDecision.Transition -> {
				writer.apply(hold, null, decision)
				true
			}
			TransitionDecision.NoChange, is TransitionDecision.Rejected -> false
		}
	}

	// 명세 7절: 판정 시각은 선점 행을 잠가 상태를 읽은 뒤에 읽는다.
	private fun decideNow(hold: Hold, event: HoldEvent): TransitionDecision {
		// 취소와 만료 판단은 결제 시도의 상태를 보지 않는다. 결과 반영을 만들 때 시도 상태를 채운다.
		val snapshot = HoldSnapshot(hold.status, hold.expiresAt, hold.currentAttemptId, currentAttemptStatus = null)
		return decide(snapshot, event, clock.instant())
	}

	private companion object {
		// 명세 I2: 한도에 드는 것은 ACTIVE, PAYING, CONFIRMED 선점이다.
		val SEAT_OWNING_STATUSES = listOf(HoldStatus.ACTIVE, HoldStatus.PAYING, HoldStatus.CONFIRMED)
	}
}
