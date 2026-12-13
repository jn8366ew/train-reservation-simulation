package com.example.trainreservation.hold.service

import com.example.trainreservation.hold.dto.result.HoldLookup
import com.example.trainreservation.hold.transaction.HoldQueryTransactions
import org.springframework.stereotype.Service

@Service
class HoldQueryService(private val queries: HoldQueryTransactions) {

    fun getHold(userId: String, holdId: Long): HoldLookup = queries.getHold(userId, holdId)
}
