package com.example.trainreservation.payment.domain

import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.domain.StockEffect
import java.time.Instant

// 판단에 필요한 것만 담는다(ADR 0003 결정 16). 선점의 상태와 결제 시도의 상태를 결제 기능에서 합친다.
// 소유자와 좌석 수는 판단에 쓰지 않아 넣지 않는다.
data class PaymentSnapshot(
    val holdStatus: HoldStatus,
    val expiresAt: Instant,
    val currentAttemptId: Long?,
    val currentAttemptStatus: PaymentAttemptStatus?,
)

sealed interface PaymentEvent {
    data object StartPayment : PaymentEvent

    data class ApplyResult(val attemptId: Long, val result: PaymentResult) : PaymentEvent
}

sealed interface PaymentTransitionDecision {
    // attemptStatus가 null이면 결제 시도는 바뀌지 않는다.
    data class Transition(
        val holdStatus: HoldStatus,
        val attemptStatus: PaymentAttemptStatus?,
        val stockEffect: StockEffect,
    ) : PaymentTransitionDecision

    // 명세가 "아무것도 바뀌지 않는다", "반영하지 않는다"라고 한 경우다. 오류가 아니다.
    data object NoChange : PaymentTransitionDecision

    data class Rejected(val reason: String) : PaymentTransitionDecision
}

// 명세 4절 H2 결제 시작, H5~H7·P1~P6 결과 반영. 취소와 만료는 HoldTransitionPolicy가 판단한다.
object PaymentTransitionPolicy {

    fun decide(state: PaymentSnapshot, event: PaymentEvent, now: Instant): PaymentTransitionDecision {
        // 명세 1절: 판정 시각이 만료 시각과 같으면 만료 후다.
        val expired = !now.isBefore(state.expiresAt)
        return when (event) {
            PaymentEvent.StartPayment -> when (state.holdStatus) {
                HoldStatus.ACTIVE ->
                    if (expired) {
                        PaymentTransitionDecision.Rejected("만료 후에는 결제를 시작할 수 없다")
                    } else {
                        PaymentTransitionDecision.Transition(
                            HoldStatus.PAYING,
                            PaymentAttemptStatus.PENDING,
                            StockEffect.NONE,
                        )
                    }

                HoldStatus.PAYING -> PaymentTransitionDecision.Rejected("미확정 결제 시도가 있다")

                HoldStatus.CONFIRMED, HoldStatus.EXPIRED, HoldStatus.CANCELLED ->
                    PaymentTransitionDecision.Rejected("종료 상태다")
            }

            is PaymentEvent.ApplyResult -> applyResult(state, event, expired)
        }
    }

    private fun applyResult(
        state: PaymentSnapshot,
        event: PaymentEvent.ApplyResult,
        expired: Boolean,
    ): PaymentTransitionDecision = when (state.holdStatus) {
        HoldStatus.ACTIVE -> PaymentTransitionDecision.Rejected("결제 중인 선점이 아니다")

        // 늦게 온 응답이나 중복 반영이다. 종료 상태는 바뀌지 않는다.
        HoldStatus.CONFIRMED, HoldStatus.EXPIRED, HoldStatus.CANCELLED -> PaymentTransitionDecision.NoChange

        HoldStatus.PAYING ->
            // 명세 8절: 시도 ID가 현재 시도와 다르면 이전 시도의 응답이라 반영하지 않는다.
            if (event.attemptId != state.currentAttemptId) {
                PaymentTransitionDecision.NoChange
            } else {
                when (state.currentAttemptStatus) {
                    PaymentAttemptStatus.PENDING, PaymentAttemptStatus.UNKNOWN ->
                        applyToOpenAttempt(state.currentAttemptStatus, event.result, expired)

                    // I4상 PAYING의 현재 시도는 미확정이다. 깨진 스냅샷이 와도 아무것도 바꾸지 않는다.
                    PaymentAttemptStatus.SUCCEEDED, PaymentAttemptStatus.FAILED, null ->
                        PaymentTransitionDecision.NoChange
                }
            }
    }

    private fun applyToOpenAttempt(
        attemptStatus: PaymentAttemptStatus,
        result: PaymentResult,
        expired: Boolean,
    ): PaymentTransitionDecision = when (result) {
        // ADR 0002 결정 6: 승인은 만료 후여도 확정한다.
        PaymentResult.APPROVED ->
            PaymentTransitionDecision.Transition(
                HoldStatus.CONFIRMED,
                PaymentAttemptStatus.SUCCEEDED,
                StockEffect.CONFIRM,
            )

        PaymentResult.DECLINED ->
            if (expired) {
                PaymentTransitionDecision.Transition(
                    HoldStatus.EXPIRED,
                    PaymentAttemptStatus.FAILED,
                    StockEffect.RELEASE,
                )
            } else {
                PaymentTransitionDecision.Transition(HoldStatus.ACTIVE, PaymentAttemptStatus.FAILED, StockEffect.NONE)
            }

        PaymentResult.INDETERMINATE ->
            if (attemptStatus == PaymentAttemptStatus.PENDING) {
                PaymentTransitionDecision.Transition(HoldStatus.PAYING, PaymentAttemptStatus.UNKNOWN, StockEffect.NONE)
            } else {
                PaymentTransitionDecision.NoChange
            }
    }
}
