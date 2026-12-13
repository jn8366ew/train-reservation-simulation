package com.example.trainreservation.train.dto.response

// 명세 16절 잔여 좌석 조회
data class TrainResponse(val trainId: Long, val availableSeats: Int)
