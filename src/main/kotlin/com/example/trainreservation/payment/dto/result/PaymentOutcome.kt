package com.example.trainreservation.payment.dto.result

import com.example.trainreservation.payment.domain.PaymentAttemptStatus

// 명세 2절 결제 시작의 응답: 확정, 실패, 확인 중
sealed interface PaymentOutcome {
    data object Confirmed : PaymentOutcome

    data object Failed : PaymentOutcome

    // 명세 16절: 응답은 시도의 현재 상태를 담는다. PENDING과 UNKNOWN을 구분해 남긴다.
    data class Checking(val status: PaymentAttemptStatus) : PaymentOutcome

    data class Rejected(val reason: PaymentRejection) : PaymentOutcome
}
