package com.example.trainreservation.train.dto.response

import com.example.trainreservation.train.domain.SeatGrade

// 명세 16절 좌석 조회: 좌석마다 번호, 등급, 가격, 상태만 준다.
data class SeatResponse(val seat: String, val grade: SeatGrade, val price: Long, val status: SeatAvailability)
