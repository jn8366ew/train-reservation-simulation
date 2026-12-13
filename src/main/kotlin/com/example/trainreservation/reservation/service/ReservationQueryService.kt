package com.example.trainreservation.reservation.service

import com.example.trainreservation.reservation.dto.result.ReservationResult
import com.example.trainreservation.reservation.transaction.ReservationQueryTransactions
import org.springframework.stereotype.Service

@Service
class ReservationQueryService(private val queries: ReservationQueryTransactions) {

    // 명세 2절 내 예약 조회. 본인 예약만 예약 ID 오름차순이다.
    fun getMyReservations(userId: String): List<ReservationResult> = queries.findMyReservations(userId)
}
