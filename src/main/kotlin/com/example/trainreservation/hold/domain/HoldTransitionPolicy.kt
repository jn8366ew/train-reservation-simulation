package com.example.trainreservation.hold.domain

import java.time.Instant

// 취소와 만료 판단에 필요한 것만 담는다(ADR 0003 결정 16). 결제 시도의 상태는 이 판단에 쓰지 않는다.
data class HoldSnapshot(val status: HoldStatus, val expiresAt: Instant)

sealed interface HoldEvent {
    data object Expire : HoldEvent

    data object Cancel : HoldEvent
}

sealed interface HoldTransitionDecision {
    data class Transition(val holdStatus: HoldStatus, val stockEffect: StockEffect) : HoldTransitionDecision

    // 명세가 "아무것도 바뀌지 않는다"라고 한 경우다. 오류가 아니다.
    data object NoChange : HoldTransitionDecision

    data class Rejected(val reason: String) : HoldTransitionDecision
}

// 명세 4절 H3 만료, H4 취소. 결제 시작과 결과 반영은 PaymentTransitionPolicy가 판단한다.
object HoldTransitionPolicy {

    fun decide(state: HoldSnapshot, event: HoldEvent, now: Instant): HoldTransitionDecision {
        // 명세 1절: 판정 시각이 만료 시각과 같으면 만료 후다.
        val expired = !now.isBefore(state.expiresAt)
        return when (event) {
            HoldEvent.Expire -> when (state.status) {
                HoldStatus.ACTIVE ->
                    if (expired) {
                        HoldTransitionDecision.Transition(HoldStatus.EXPIRED, StockEffect.RELEASE)
                    } else {
                        HoldTransitionDecision.Rejected("만료 전이다")
                    }

                HoldStatus.PAYING -> HoldTransitionDecision.Rejected("만료 작업은 PAYING을 건드리지 않는다")

                HoldStatus.CONFIRMED, HoldStatus.EXPIRED, HoldStatus.CANCELLED ->
                    HoldTransitionDecision.Rejected("종료 상태다")
            }

            HoldEvent.Cancel -> when (state.status) {
                HoldStatus.ACTIVE -> HoldTransitionDecision.Transition(HoldStatus.CANCELLED, StockEffect.RELEASE)

                HoldStatus.PAYING -> HoldTransitionDecision.Rejected("미확정 결제 시도가 있다")

                // 명세 5절: 이미 취소된 선점을 다시 취소하면 아무것도 바뀌지 않는다.
                HoldStatus.CANCELLED -> HoldTransitionDecision.NoChange

                HoldStatus.CONFIRMED, HoldStatus.EXPIRED -> HoldTransitionDecision.Rejected("종료 상태다")
            }
        }
    }
}
