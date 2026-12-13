package com.example.trainreservation.train.controller

import com.example.trainreservation.common.web.errorResponse
import com.example.trainreservation.train.dto.response.SeatAvailability
import com.example.trainreservation.train.dto.response.SeatResponse
import com.example.trainreservation.train.dto.response.SeatsResponse
import com.example.trainreservation.train.dto.response.TrainResponse
import com.example.trainreservation.train.dto.result.SeatResult
import com.example.trainreservation.train.service.TrainQueryService
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController

@RestController
class TrainController(private val trains: TrainQueryService) {

    // 잔여 좌석 조회는 누가 묻든 답이 같아 사용자 ID를 받지 않는다.
    @GetMapping("/trains/{id}")
    fun getAvailableSeats(@PathVariable id: Long): ResponseEntity<Any> = trains.getAvailableSeats(id)
        ?.let { ResponseEntity.ok<Any>(TrainResponse(id, it)) }
        ?: trainNotFoundResponse()

    // 좌석 조회도 누가 묻든 답이 같아 사용자 ID를 받지 않는다(명세 16절). 결과가 null이면 열차가 없다.
    @GetMapping("/trains/{id}/seats")
    fun getSeats(@PathVariable id: Long): ResponseEntity<Any> = trains.getSeats(id)
        ?.let { seats -> ResponseEntity.ok<Any>(SeatsResponse(id, seats.map { it.toResponse() })) }
        ?: trainNotFoundResponse()
}

// 열차 조회의 열차 없음. 선점 생성의 거절 사유(HoldRejection)와 공개 코드만 같고 서로 참조하지 않는다.
private fun trainNotFoundResponse(): ResponseEntity<Any> = errorResponse(HttpStatus.NOT_FOUND, "TRAIN_NOT_FOUND")

private fun SeatResult.toResponse(): SeatResponse {
    val status = if (available) SeatAvailability.AVAILABLE else SeatAvailability.UNAVAILABLE
    return SeatResponse(number.toString(), grade, price, status)
}
