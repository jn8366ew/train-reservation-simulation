package com.example.trainreservation.hold

import org.hibernate.exception.ConstraintViolationException
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration

// 명세 13절의 예시값이다. 실험하면서 바꿀 수 있게 설정으로 뺀다.
@ConfigurationProperties("reservation")
data class ReservationProperties(
	val holdDuration: Duration,
	val userSeatLimit: Int,
	val pendingRecoveryThreshold: Duration,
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
	private val transactions: HoldTransactions,
	private val holds: HoldRepository,
	private val clock: Clock,
	private val writer: TransitionWriter,
) {

	// 트랜잭션을 걸지 않는다. 이유는 둘이다.
	// 1. 같은 요청 키의 동시 요청은 저장에서 고유 제약 위반이 된다. PostgreSQL은 위반이 난 트랜잭션에서 더 이상 조회를 받지 않으므로
	//    다시 조회는 그 트랜잭션이 끝난 뒤 새 트랜잭션에서 해야 한다.
	// 2. 검사에서 거절할 때 HoldTransactions.create는 롤백만 표시하고 정상 반환한다. 바깥에 트랜잭션이 또 있으면
	//    바깥이 커밋할 때 UnexpectedRollbackException이 난다.
	fun create(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation =
		try {
			transactions.create(userId, trainId, seats, requestKey)
		} catch (e: DataIntegrityViolationException) {
			if (!isRequestKeyViolation(e)) throw e
			transactions.findExisting(userId, trainId, seats, requestKey)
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
}

// V1 마이그레이션의 unique (user_id, request_key)에 PostgreSQL이 붙인 이름이다.
private const val REQUEST_KEY_CONSTRAINT = "hold_user_id_request_key_key"

// 다른 제약 위반(재고 check 등)은 같은 요청 키의 문제가 아니므로 그대로 던진다.
private fun isRequestKeyViolation(e: DataIntegrityViolationException): Boolean =
	generateSequence<Throwable>(e) { it.cause }
		.filterIsInstance<ConstraintViolationException>()
		.any { it.constraintName == REQUEST_KEY_CONSTRAINT }
