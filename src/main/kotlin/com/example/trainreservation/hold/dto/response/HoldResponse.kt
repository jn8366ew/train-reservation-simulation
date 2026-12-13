package com.example.trainreservation.hold.dto.response

import com.example.trainreservation.hold.domain.HoldStatus
import java.time.Instant

// 명세 16절: seats는 좌석 번호 목록이고 좌석 수는 따로 주지 않는다. amount는 선점에 저장된 금액이다.
data class HoldResponse(
    val holdId: Long,
    val trainId: Long,
    val seats: List<String>,
    val amount: Long,
    val status: HoldStatus,
    val expiresAt: Instant,
)
