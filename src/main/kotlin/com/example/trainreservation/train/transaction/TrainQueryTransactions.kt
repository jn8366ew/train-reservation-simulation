package com.example.trainreservation.train.transaction

import com.example.trainreservation.train.dto.result.SeatResult
import com.example.trainreservation.train.repository.TrainSeatQueryRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Component
class TrainQueryTransactions(private val seats: TrainSeatQueryRepository) {

    @Transactional(readOnly = true)
    fun countAvailableSeats(trainId: Long): Int? = seats.countAvailableSeats(trainId)

    @Transactional(readOnly = true)
    fun findSeats(trainId: Long): List<SeatResult>? = seats.findSeats(trainId)
}
