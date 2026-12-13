package com.example.trainreservation.hold.dto.result

import com.example.trainreservation.hold.domain.Hold
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.train.domain.SeatNumber
import java.time.Instant

// 선점 생성·조회·취소의 결과로 넘기는 선점. 엔티티를 트랜잭션 밖으로 내보내지 않으려고 값만 옮긴다.
// seats는 그 선점의 좌석 번호다. Hold 엔티티는 좌석 연결을 매핑하지 않아 따로 읽은 값을 받는다.
data class HoldResult(
    val id: Long,
    val trainId: Long,
    val seats: List<SeatNumber>,
    val amount: Long,
    val status: HoldStatus,
    val expiresAt: Instant,
)

fun Hold.toResult(seats: List<SeatNumber>): HoldResult = HoldResult(id!!, trainId, seats, amount, status, expiresAt)
