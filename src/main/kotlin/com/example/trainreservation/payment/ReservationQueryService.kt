package com.example.trainreservation.payment

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

data class ReservationView(val reservationId: Long, val holdId: Long)

@Service
class ReservationQueryService(private val reservations: ReservationRepository) {

	@Transactional(readOnly = true)
	fun myReservations(userId: String): List<ReservationView> =
		reservations.findByUserId(userId).map { ReservationView(it.id!!, it.holdId) }
}
