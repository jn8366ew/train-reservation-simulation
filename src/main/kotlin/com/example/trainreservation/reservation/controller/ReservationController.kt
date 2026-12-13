package com.example.trainreservation.reservation.controller

import com.example.trainreservation.common.web.USER_ID_HEADER
import com.example.trainreservation.common.web.withHeaders
import com.example.trainreservation.reservation.dto.response.ReservationResponse
import com.example.trainreservation.reservation.service.ReservationQueryService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

@RestController
class ReservationController(private val queries: ReservationQueryService) {

    @GetMapping("/reservations")
    fun getMyReservations(@RequestHeader(USER_ID_HEADER, required = false) userId: String?): ResponseEntity<Any> =
        withHeaders(userId, null, needsRequestKey = false) { user, _ ->
            ResponseEntity.ok(queries.getMyReservations(user).map { ReservationResponse(it.reservationId, it.holdId) })
        }
}
