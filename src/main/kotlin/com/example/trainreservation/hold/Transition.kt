package com.example.trainreservation.hold

import java.time.Instant

// 상태 이름은 명세 3절을 그대로 쓴다.
enum class HoldStatus { ACTIVE, PAYING, CONFIRMED, EXPIRED, CANCELLED }

enum class PaymentAttemptStatus { PENDING, UNKNOWN, SUCCEEDED, FAILED }

// 판단에 필요한 것만 담는다(ADR 0003 결정 16). 소유자와 좌석 수는 판단에 쓰지 않아 넣지 않는다.
data class HoldSnapshot(
	val status: HoldStatus,
	val expiresAt: Instant,
	val currentAttemptId: Long?,
	val currentAttemptStatus: PaymentAttemptStatus?,
)

// 처리 중, 응답 없음, 요청 오류는 전이가 같아 INDETERMINATE 하나로 묶는다(명세 1절 "결과 불명").
enum class PaymentResult { APPROVED, DECLINED, INDETERMINATE }

sealed interface HoldEvent {
	data object StartPayment : HoldEvent
	data object Expire : HoldEvent
	data object Cancel : HoldEvent
	data class ApplyResult(val attemptId: Long, val result: PaymentResult) : HoldEvent
}

enum class StockEffect {
	NONE,

	// 선점 −n, 판매 가능 +n
	RELEASE,

	// 선점 −n, 확정 +n
	CONFIRM,
}

sealed interface TransitionDecision {
	// attemptStatus가 null이면 결제 시도는 바뀌지 않는다.
	data class Transition(
		val holdStatus: HoldStatus,
		val attemptStatus: PaymentAttemptStatus?,
		val stockEffect: StockEffect,
	) : TransitionDecision

	// 명세가 "아무것도 바뀌지 않는다", "반영하지 않는다"라고 한 경우다. 오류가 아니다.
	data object NoChange : TransitionDecision

	data class Rejected(val reason: String) : TransitionDecision
}

fun decide(state: HoldSnapshot, event: HoldEvent, now: Instant): TransitionDecision {
	// 명세 1절: 판정 시각이 만료 시각과 같으면 만료 후다.
	val expired = !now.isBefore(state.expiresAt)
	return when (event) {
		HoldEvent.StartPayment -> when (state.status) {
			HoldStatus.ACTIVE ->
				if (expired) TransitionDecision.Rejected("만료 후에는 결제를 시작할 수 없다")
				else TransitionDecision.Transition(HoldStatus.PAYING, PaymentAttemptStatus.PENDING, StockEffect.NONE)
			HoldStatus.PAYING -> TransitionDecision.Rejected("미확정 결제 시도가 있다")
			HoldStatus.CONFIRMED, HoldStatus.EXPIRED, HoldStatus.CANCELLED -> TransitionDecision.Rejected("종료 상태다")
		}

		HoldEvent.Expire -> when (state.status) {
			HoldStatus.ACTIVE ->
				if (expired) TransitionDecision.Transition(HoldStatus.EXPIRED, null, StockEffect.RELEASE)
				else TransitionDecision.Rejected("만료 전이다")
			HoldStatus.PAYING -> TransitionDecision.Rejected("만료 작업은 PAYING을 건드리지 않는다")
			HoldStatus.CONFIRMED, HoldStatus.EXPIRED, HoldStatus.CANCELLED -> TransitionDecision.Rejected("종료 상태다")
		}

		HoldEvent.Cancel -> when (state.status) {
			HoldStatus.ACTIVE -> TransitionDecision.Transition(HoldStatus.CANCELLED, null, StockEffect.RELEASE)
			HoldStatus.PAYING -> TransitionDecision.Rejected("미확정 결제 시도가 있다")
			// 명세 5절: 이미 취소된 선점을 다시 취소하면 아무것도 바뀌지 않는다.
			HoldStatus.CANCELLED -> TransitionDecision.NoChange
			HoldStatus.CONFIRMED, HoldStatus.EXPIRED -> TransitionDecision.Rejected("종료 상태다")
		}

		is HoldEvent.ApplyResult -> applyResult(state, event, expired)
	}
}

private fun applyResult(state: HoldSnapshot, event: HoldEvent.ApplyResult, expired: Boolean): TransitionDecision =
	when (state.status) {
		HoldStatus.ACTIVE -> TransitionDecision.Rejected("결제 중인 선점이 아니다")
		// 늦게 온 응답이나 중복 반영이다. 종료 상태는 바뀌지 않는다.
		HoldStatus.CONFIRMED, HoldStatus.EXPIRED, HoldStatus.CANCELLED -> TransitionDecision.NoChange
		HoldStatus.PAYING ->
			// 명세 8절: 시도 ID가 현재 시도와 다르면 이전 시도의 응답이라 반영하지 않는다.
			if (event.attemptId != state.currentAttemptId) TransitionDecision.NoChange
			else when (state.currentAttemptStatus) {
				PaymentAttemptStatus.PENDING, PaymentAttemptStatus.UNKNOWN ->
					applyToOpenAttempt(state.currentAttemptStatus, event.result, expired)
				// I4상 PAYING의 현재 시도는 미확정이다. 깨진 스냅샷이 와도 아무것도 바꾸지 않는다.
				PaymentAttemptStatus.SUCCEEDED, PaymentAttemptStatus.FAILED, null -> TransitionDecision.NoChange
			}
	}

private fun applyToOpenAttempt(
	attemptStatus: PaymentAttemptStatus,
	result: PaymentResult,
	expired: Boolean,
): TransitionDecision = when (result) {
	// ADR 0002 결정 6: 승인은 만료 후여도 확정한다.
	PaymentResult.APPROVED ->
		TransitionDecision.Transition(HoldStatus.CONFIRMED, PaymentAttemptStatus.SUCCEEDED, StockEffect.CONFIRM)
	PaymentResult.DECLINED ->
		if (expired) TransitionDecision.Transition(HoldStatus.EXPIRED, PaymentAttemptStatus.FAILED, StockEffect.RELEASE)
		else TransitionDecision.Transition(HoldStatus.ACTIVE, PaymentAttemptStatus.FAILED, StockEffect.NONE)
	PaymentResult.INDETERMINATE ->
		if (attemptStatus == PaymentAttemptStatus.PENDING)
			TransitionDecision.Transition(HoldStatus.PAYING, PaymentAttemptStatus.UNKNOWN, StockEffect.NONE)
		else TransitionDecision.NoChange
}
