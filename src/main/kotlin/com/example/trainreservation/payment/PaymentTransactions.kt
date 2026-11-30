package com.example.trainreservation.payment

import com.example.trainreservation.hold.HoldEvent
import com.example.trainreservation.hold.HoldRepository
import com.example.trainreservation.hold.HoldSnapshot
import com.example.trainreservation.hold.PaymentAttemptStatus
import com.example.trainreservation.hold.PaymentResult
import com.example.trainreservation.hold.TransitionDecision
import com.example.trainreservation.hold.TransitionWriter
import com.example.trainreservation.hold.decide
import com.example.trainreservation.train.TrainRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

// 명세 9절의 두 트랜잭션. PaymentService와 다른 빈이라 호출이 트랜잭션 프록시를 거친다.
@Component
class PaymentTransactions(
	private val holds: HoldRepository,
	private val trains: TrainRepository,
	private val attempts: PaymentAttemptRepository,
	private val writer: TransitionWriter,
	private val clock: Clock,
) {

	// 명세 9절 1단계: 결제 시도를 PENDING으로, 선점을 PAYING으로 저장하고 커밋한다.
	@Transactional
	fun begin(userId: String, holdId: Long, requestKey: String): PaymentBegin {
		val hold = holds.findByIdForUpdate(holdId) ?: return PaymentBegin.Rejected(PaymentRejection.HOLD_NOT_FOUND)
		// 명세 4절: 소유자가 아닌 사용자의 결제 시작은 거절한다. decide에는 소유자가 없어 여기서 막는다.
		if (hold.userId != userId) return PaymentBegin.Rejected(PaymentRejection.NOT_OWNER)

		// 명세 5절: 같은 (선점, 요청 키)면 새 시도를 만들지 않고 PG도 부르지 않는다.
		attempts.findByHoldIdAndRequestKey(holdId, requestKey)?.let { return PaymentBegin.Existing(outcomeOf(it.status)) }

		val snapshot = HoldSnapshot(hold.status, hold.expiresAt, hold.currentAttemptId, currentAttemptStatus = null)
		return when (val decision = decide(snapshot, HoldEvent.StartPayment, clock.instant())) {
			is TransitionDecision.Transition -> {
				// 명세 1절: 결제 금액은 서버가 단가 × 좌석 수로 계산한다. 단가는 바뀌지 않아 락 없이 읽는다.
				val train = trains.findById(hold.trainId).orElseThrow()
				val attempt = attempts.save(
					PaymentAttempt(
						holdId = holdId,
						requestKey = requestKey,
						// 요청 키와 섞지 않는다(작업 규칙 5절). 시도마다 새로 만든다.
						pgIdempotencyKey = "pg-" + UUID.randomUUID(),
						amount = train.unitPrice * hold.seats,
						status = PaymentAttemptStatus.PENDING,
						createdAt = clock.instant(),
					),
				)
				hold.currentAttemptId = attempt.id
				writer.apply(hold, attempt, decision)
				PaymentBegin.Started(holdId, attempt.id!!, attempt.pgIdempotencyKey, attempt.amount)
			}
			TransitionDecision.NoChange, is TransitionDecision.Rejected -> PaymentBegin.Rejected(PaymentRejection.NOT_PAYABLE)
		}
	}

	// 명세 9절 3단계: 선점 → 열차 순으로 잠그고 결과를 한 트랜잭션으로 반영한다.
	@Transactional
	fun applyResult(holdId: Long, attemptId: Long, result: PaymentResult): PaymentOutcome {
		val hold = holds.findByIdForUpdate(holdId) ?: error("선점 ${holdId}가 없다")
		val attempt = attempts.findById(attemptId).orElseThrow()
		val current = hold.currentAttemptId?.let { attempts.findById(it).orElseThrow() }
		// 명세 7절: 판정 시각은 선점 행을 잠가 상태를 읽은 뒤에 읽는다. 명세 8절: 시도 ID와 현재 상태를 둘 다 넘긴다.
		val snapshot = HoldSnapshot(hold.status, hold.expiresAt, hold.currentAttemptId, current?.status)
		when (val decision = decide(snapshot, HoldEvent.ApplyResult(attemptId, result), clock.instant())) {
			is TransitionDecision.Transition -> writer.apply(hold, attempt, decision)
			TransitionDecision.NoChange, is TransitionDecision.Rejected -> Unit
		}
		return outcomeOf(attempt.status)
	}

	private fun outcomeOf(status: PaymentAttemptStatus): PaymentOutcome = when (status) {
		PaymentAttemptStatus.SUCCEEDED -> PaymentOutcome.Confirmed
		PaymentAttemptStatus.FAILED -> PaymentOutcome.Failed
		// 명세 5절: 시도가 미확정이면 "확인 중"을 응답한다.
		PaymentAttemptStatus.PENDING, PaymentAttemptStatus.UNKNOWN -> PaymentOutcome.Checking(status)
	}
}
