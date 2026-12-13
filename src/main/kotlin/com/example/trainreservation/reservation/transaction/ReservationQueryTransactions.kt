package com.example.trainreservation.reservation.transaction

import com.example.trainreservation.reservation.dto.result.ReservationResult
import com.example.trainreservation.reservation.repository.ReservationRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Component
class ReservationQueryTransactions(private val reservations: ReservationRepository) {

    @Transactional(readOnly = true)
    fun findMyReservations(userId: String): List<ReservationResult> =
        reservations.findByUserId(userId).map { ReservationResult(it.id!!, it.holdId) }
}
