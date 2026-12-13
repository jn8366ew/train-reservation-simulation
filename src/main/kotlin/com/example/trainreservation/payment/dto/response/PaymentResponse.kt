package com.example.trainreservation.payment.dto.response

import com.example.trainreservation.payment.domain.PaymentAttemptStatus

// 명세 16절: 결제 시작의 응답은 결제 시도의 현재 상태를 담는다.
data class PaymentResponse(val status: PaymentAttemptStatus)
