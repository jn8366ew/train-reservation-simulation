package com.example.trainreservation.payment.dto.result

// 명세 9절 첫 단계(저장)의 결과
sealed interface PaymentBegin {
    data class Started(val holdId: Long, val attemptId: Long, val pgIdempotencyKey: String, val amount: Long) :
        PaymentBegin

    // 명세 5절: 같은 (선점, 요청 키)의 재전송에는 기존 결제 시도의 현재 상태를 돌려준다.
    data class Existing(val outcome: PaymentOutcome) : PaymentBegin

    data class Rejected(val reason: PaymentRejection) : PaymentBegin
}

enum class PaymentRejection { HOLD_NOT_FOUND, NOT_OWNER, NOT_PAYABLE }
