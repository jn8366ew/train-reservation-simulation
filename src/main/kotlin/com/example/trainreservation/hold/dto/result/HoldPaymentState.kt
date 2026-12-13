package com.example.trainreservation.hold.dto.result

import com.example.trainreservation.hold.domain.HoldStatus
import java.time.Instant

// 결제 기능이 잠근 선점에서 읽는 값. 엔티티를 넘기지 않아 결제 기능이 선점을 직접 바꾸지 못한다.
data class HoldPaymentState(
    val holdId: Long,
    val userId: String,
    val status: HoldStatus,
    val expiresAt: Instant,
    val currentAttemptId: Long?,
    val amount: Long,
)
