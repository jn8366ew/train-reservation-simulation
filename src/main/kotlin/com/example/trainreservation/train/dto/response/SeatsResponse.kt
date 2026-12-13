package com.example.trainreservation.train.dto.response

data class SeatsResponse(val trainId: Long, val seats: List<SeatResponse>)
