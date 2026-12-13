package com.example.trainreservation.payment.web

import com.example.trainreservation.common.web.ErrorResponse
import com.example.trainreservation.payment.controller.toResponseEntity
import com.example.trainreservation.payment.domain.PaymentAttemptStatus
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.dto.result.PaymentRejection
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.http.ResponseEntity
import kotlin.test.assertEquals

// 서버 없이 변환 함수만 확인한다. 기대값은 명세 16절의 응답 코드 표에서 옮겼다. 결제 시작의 것이다.
class PaymentResponseMappingTest {

    data class Case(val name: String, val response: ResponseEntity<Any>, val status: Int, val code: String?) {
        override fun toString() = name
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `16절 응답 코드 - 서비스 결과를 응답 코드와 사유 코드로 바꾼다`(case: Case) {
        assertEquals(case.status, case.response.statusCode.value())
        assertEquals(case.code, (case.response.body as? ErrorResponse)?.code)
    }

    companion object {
        @JvmStatic
        fun cases() = listOf(
            Case("결제 SUCCEEDED", PaymentOutcome.Confirmed.toResponseEntity(), 200, null),
            Case("결제 FAILED", PaymentOutcome.Failed.toResponseEntity(), 200, null),
            Case("결제 PENDING", PaymentOutcome.Checking(PaymentAttemptStatus.PENDING).toResponseEntity(), 202, null),
            Case("결제 UNKNOWN", PaymentOutcome.Checking(PaymentAttemptStatus.UNKNOWN).toResponseEntity(), 202, null),
            Case(
                "결제 선점 없음",
                PaymentOutcome.Rejected(PaymentRejection.HOLD_NOT_FOUND).toResponseEntity(),
                404,
                "HOLD_NOT_FOUND",
            ),
            Case(
                "결제 소유자 아님",
                PaymentOutcome.Rejected(PaymentRejection.NOT_OWNER).toResponseEntity(),
                404,
                "HOLD_NOT_FOUND",
            ),
            Case(
                "결제 상태상 불가",
                PaymentOutcome.Rejected(PaymentRejection.NOT_PAYABLE).toResponseEntity(),
                409,
                "NOT_PAYABLE",
            ),
        )
    }
}
