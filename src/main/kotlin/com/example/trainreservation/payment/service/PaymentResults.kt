package com.example.trainreservation.payment.service

import com.example.trainreservation.payment.domain.PaymentResult
import com.example.trainreservation.payment.gateway.PgResponse
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger(PaymentCommandService::class.java)

// 명세 1절 결과 불명, 11절 요청 오류의 처리: 승인과 거절 말고는 모두 결과 불명으로 다룬다.
// 두 결제 시작 경로와 복구 작업이 같은 변환을 쓴다.
fun resultOf(response: PgResponse, attemptId: Long): PaymentResult = when (response) {
    PgResponse.Approved -> PaymentResult.APPROVED

    PgResponse.Declined -> PaymentResult.DECLINED

    PgResponse.RequestError -> {
        // 명세 11절: 요청 오류는 확정 실패로 반영하지 않고 오류 로그를 남긴다. 저절로 수렴하지 않아 사람이 찾을 수 있게 시도 ID를 남긴다.
        log.error("모의 PG가 요청 오류로 응답했다. 결과 불명으로 다룬다. 결제 시도 {}", attemptId)
        PaymentResult.INDETERMINATE
    }

    PgResponse.Processing, PgResponse.NoResponse -> PaymentResult.INDETERMINATE
}
