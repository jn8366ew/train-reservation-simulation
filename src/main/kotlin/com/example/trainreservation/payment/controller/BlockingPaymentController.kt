package com.example.trainreservation.payment.controller

import com.example.trainreservation.common.web.REQUEST_KEY_HEADER
import com.example.trainreservation.common.web.USER_ID_HEADER
import com.example.trainreservation.common.web.withHeaders
import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.service.PaymentCommandService
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

// 결제 시작(POST /holds/{id}/payments)은 처리 방식(ADR 0012의 payment.start-model)마다 컨트롤러가 다르다.
// 이 컨트롤러와 CoroutinePaymentController 가운데 하나만 만든다.
// 지금 방식: Tomcat 스레드가 요청 하나를 끝까지 맡는다. 설정이 없으면 이 방식이다.
@RestController
@ConditionalOnProperty(name = ["payment.start-model"], havingValue = "blocking", matchIfMissing = true)
class BlockingPaymentController(private val payments: PaymentCommandService) {

    @PostMapping("/holds/{id}/payments")
    fun startPayment(
        @PathVariable id: Long,
        @RequestHeader(USER_ID_HEADER, required = false) userId: String?,
        @RequestHeader(REQUEST_KEY_HEADER, required = false) requestKey: String?,
    ): ResponseEntity<Any> = withHeaders(userId, requestKey, needsRequestKey = true) { user, key ->
        payments.startPayment(StartPaymentCommand(user, id, key!!)).toResponseEntity()
    }
}
