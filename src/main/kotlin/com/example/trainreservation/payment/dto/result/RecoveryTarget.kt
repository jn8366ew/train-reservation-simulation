package com.example.trainreservation.payment.dto.result

// 복구 작업이 다시 요청할 결제 시도. 명세 9절: 저장된 시도 ID, PG 멱등 키, 금액을 그대로 쓴다.
data class RecoveryTarget(val attemptId: Long, val holdId: Long, val pgIdempotencyKey: String, val amount: Long)
