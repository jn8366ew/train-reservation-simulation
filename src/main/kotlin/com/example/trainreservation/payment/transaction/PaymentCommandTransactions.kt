package com.example.trainreservation.payment.transaction

import com.example.trainreservation.hold.domain.StockEffect
import com.example.trainreservation.hold.transaction.HoldCommandTransactions
import com.example.trainreservation.payment.domain.PaymentAttempt
import com.example.trainreservation.payment.domain.PaymentAttemptStatus
import com.example.trainreservation.payment.domain.PaymentEvent
import com.example.trainreservation.payment.domain.PaymentResult
import com.example.trainreservation.payment.domain.PaymentSnapshot
import com.example.trainreservation.payment.domain.PaymentTransitionDecision
import com.example.trainreservation.payment.domain.PaymentTransitionPolicy
import com.example.trainreservation.payment.dto.result.PaymentBegin
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.dto.result.PaymentRejection
import com.example.trainreservation.payment.repository.PaymentAttemptRepository
import com.example.trainreservation.reservation.transaction.ReservationCommandTransactions
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

// 명세 9절의 두 트랜잭션. 결제 시도는 여기서 바꾸고, 선점과 예약의 변경은 각 기능의 Transactions에 참여 요청한다.
// 결제 결과에 따른 세 기능의 변경이 이 트랜잭션 하나로 커밋·롤백된다.
@Component
class PaymentCommandTransactions(
    private val attempts: PaymentAttemptRepository,
    private val holds: HoldCommandTransactions,
    private val reservations: ReservationCommandTransactions,
    private val clock: Clock,
) {

    // 명세 9절 1단계: 결제 시도를 PENDING으로, 선점을 PAYING으로 저장하고 커밋한다.
    @Transactional
    fun beginPayment(userId: String, holdId: Long, requestKey: String): PaymentBegin {
        val hold = holds.lockForPayment(holdId) ?: return PaymentBegin.Rejected(PaymentRejection.HOLD_NOT_FOUND)
        // 명세 4절: 소유자가 아닌 사용자의 결제 시작은 거절한다. 전이 정책에는 소유자가 없어 여기서 막는다.
        if (hold.userId != userId) return PaymentBegin.Rejected(PaymentRejection.NOT_OWNER)

        // 명세 5절: 같은 (선점, 요청 키)면 새 시도를 만들지 않고 PG도 부르지 않는다.
        attempts.findByHoldIdAndRequestKey(holdId, requestKey)?.let {
            return PaymentBegin.Existing(outcomeOf(it.status))
        }

        val snapshot = PaymentSnapshot(hold.status, hold.expiresAt, hold.currentAttemptId, currentAttemptStatus = null)
        return when (
            val decision = PaymentTransitionPolicy.decide(
                snapshot,
                PaymentEvent.StartPayment,
                clock.instant(),
            )
        ) {
            is PaymentTransitionDecision.Transition -> {
                val attempt = attempts.save(
                    PaymentAttempt(
                        holdId = holdId,
                        requestKey = requestKey,
                        // 요청 키와 섞지 않는다(작업 규칙 5절). 시도마다 새로 만든다.
                        pgIdempotencyKey = "pg-" + UUID.randomUUID(),
                        // 명세 9절 1단계: 결제 금액은 선점에 저장된 금액을 읽는다. 여기서 다시 계산하지 않는다.
                        amount = hold.amount,
                        status = PaymentAttemptStatus.PENDING,
                        createdAt = clock.instant(),
                    ),
                )
                apply(holdId, attempt, decision, newAttemptId = attempt.id)
                PaymentBegin.Started(holdId, attempt.id!!, attempt.pgIdempotencyKey, attempt.amount)
            }

            PaymentTransitionDecision.NoChange, is PaymentTransitionDecision.Rejected -> PaymentBegin.Rejected(
                PaymentRejection.NOT_PAYABLE,
            )
        }
    }

    // 명세 9절 3단계: 선점 행을 먼저 잠그고(명세 8절) 결과를 한 트랜잭션으로 반영한다.
    @Transactional
    fun applyPaymentResult(holdId: Long, attemptId: Long, result: PaymentResult): PaymentOutcome {
        val hold = holds.lockForPayment(holdId) ?: error("선점 ${holdId}가 없다")
        val attempt = attempts.findById(attemptId).orElseThrow()
        val current = hold.currentAttemptId?.let { attempts.findById(it).orElseThrow() }
        // 명세 7절: 판정 시각은 선점 행을 잠가 상태를 읽은 뒤에 읽는다. 명세 8절: 시도 ID와 현재 상태를 둘 다 넘긴다.
        val snapshot = PaymentSnapshot(hold.status, hold.expiresAt, hold.currentAttemptId, current?.status)
        val event = PaymentEvent.ApplyResult(attemptId, result)
        when (val decision = PaymentTransitionPolicy.decide(snapshot, event, clock.instant())) {
            is PaymentTransitionDecision.Transition -> apply(holdId, attempt, decision, newAttemptId = null)
            PaymentTransitionDecision.NoChange, is PaymentTransitionDecision.Rejected -> Unit
        }
        return outcomeOf(attempt.status)
    }

    // 전이를 저장한다. 선점 쪽은 선점 기능이, 예약 생성은 예약 기능이 같은 트랜잭션 안에서 반영한다.
    private fun apply(
        holdId: Long,
        attempt: PaymentAttempt,
        transition: PaymentTransitionDecision.Transition,
        newAttemptId: Long?,
    ) {
        holds.applyPaymentTransition(holdId, transition.holdStatus, transition.stockEffect, newAttemptId)
        transition.attemptStatus?.let { attempt.status = it }
        when (transition.stockEffect) {
            // 명세 I6: 승인으로 확정되면 예약을 한 건 만든다.
            StockEffect.CONFIRM -> reservations.createReservation(holdId)

            StockEffect.NONE, StockEffect.RELEASE -> Unit
        }
    }

    private fun outcomeOf(status: PaymentAttemptStatus): PaymentOutcome = when (status) {
        PaymentAttemptStatus.SUCCEEDED -> PaymentOutcome.Confirmed

        PaymentAttemptStatus.FAILED -> PaymentOutcome.Failed

        // 명세 5절: 시도가 미확정이면 "확인 중"을 응답한다.
        PaymentAttemptStatus.PENDING, PaymentAttemptStatus.UNKNOWN -> PaymentOutcome.Checking(status)
    }
}
