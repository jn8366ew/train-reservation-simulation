package com.example.trainreservation.payment.controller

import com.example.trainreservation.common.web.REQUEST_KEY_HEADER
import com.example.trainreservation.common.web.USER_ID_HEADER
import com.example.trainreservation.common.web.headerRejection
import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.service.CoroutinePaymentService
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

// ADR 0012의 coroutine 방식: suspend 함수라 Spring MVC가 비동기 처리로 넘긴다. 헤더 검사와 응답 코드 대응은 지금 방식과 같다.
@RestController
@ConditionalOnProperty(name = ["payment.start-model"], havingValue = "coroutine")
class CoroutinePaymentController(private val payments: CoroutinePaymentService) {

    @PostMapping("/holds/{id}/payments")
    suspend fun startPayment(
        @PathVariable id: Long,
        @RequestHeader(USER_ID_HEADER, required = false) userId: String?,
        @RequestHeader(REQUEST_KEY_HEADER, required = false) requestKey: String?,
    ): ResponseEntity<Any> {
        headerRejection(userId, requestKey, needsRequestKey = true)?.let { return it }
        // 거절이 없으면 두 헤더 모두 비어 있지 않다.
        return payments.startPayment(StartPaymentCommand(userId!!, id, requestKey!!)).toResponseEntity()
    }
}
