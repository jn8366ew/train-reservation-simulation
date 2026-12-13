package com.example.trainreservation.train.service

import com.example.trainreservation.train.dto.result.SeatResult
import com.example.trainreservation.train.transaction.TrainQueryTransactions
import org.springframework.stereotype.Service

// 명세 2절 잔여 좌석 조회와 좌석 조회. null이면 열차가 없다.
@Service
class TrainQueryService(private val transactions: TrainQueryTransactions) {

    fun getAvailableSeats(trainId: Long): Int? = transactions.countAvailableSeats(trainId)

    fun getSeats(trainId: Long): List<SeatResult>? = transactions.findSeats(trainId)
}
