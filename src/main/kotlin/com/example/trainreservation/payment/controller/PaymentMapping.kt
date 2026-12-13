package com.example.trainreservation.payment.controller

import com.example.trainreservation.common.web.errorResponse
import com.example.trainreservation.payment.domain.PaymentAttemptStatus
import com.example.trainreservation.payment.dto.response.PaymentResponse
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.dto.result.PaymentRejection
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity

// 명세 16절의 응답 코드 표 가운데 결제 시작의 것. 두 처리 방식의 컨트롤러가 함께 쓴다. 서버 없이 테스트할 수 있게 순수 함수로 둔다.
fun PaymentOutcome.toResponseEntity(): ResponseEntity<Any> = when (this) {
    PaymentOutcome.Confirmed -> reply(HttpStatus.OK, PaymentResponse(PaymentAttemptStatus.SUCCEEDED))

    PaymentOutcome.Failed -> reply(HttpStatus.OK, PaymentResponse(PaymentAttemptStatus.FAILED))

    is PaymentOutcome.Checking -> reply(HttpStatus.ACCEPTED, PaymentResponse(status))

    is PaymentOutcome.Rejected -> when (reason) {
        // 명세 16절: 소유자 아님도 대상 없음과 같은 404다. 남의 선점이 있다는 것을 드러내지 않게 사유 코드도 같다.
        PaymentRejection.HOLD_NOT_FOUND, PaymentRejection.NOT_OWNER -> errorResponse(
            HttpStatus.NOT_FOUND,
            "HOLD_NOT_FOUND",
        )

        PaymentRejection.NOT_PAYABLE -> errorResponse(HttpStatus.CONFLICT, reason.name)
    }
}

private fun reply(status: HttpStatus, body: Any): ResponseEntity<Any> = ResponseEntity.status(status).body(body)
