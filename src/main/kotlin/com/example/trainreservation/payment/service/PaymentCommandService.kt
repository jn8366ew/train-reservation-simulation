package com.example.trainreservation.payment.service

import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.dto.result.PaymentBegin
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.gateway.PaymentGateway
import com.example.trainreservation.payment.gateway.PgResponse
import com.example.trainreservation.payment.transaction.PaymentCommandTransactions
import org.springframework.stereotype.Service

// 트랜잭션을 걸지 않는다. 명세 9절: PG 호출은 DB 트랜잭션 밖에서 한다.
// 세 단계를 따로 부를 수 있게 둔다. 단계 사이의 상황(만료 경합, 장애 지점)을 테스트가 재현한다.
@Service
class PaymentCommandService(private val transactions: PaymentCommandTransactions, private val gateway: PaymentGateway) {

    fun startPayment(command: StartPaymentCommand): PaymentOutcome = when (val begun = begin(command)) {
        is PaymentBegin.Started -> applyResult(begun, requestPg(begun))
        is PaymentBegin.Existing -> begun.outcome
        is PaymentBegin.Rejected -> PaymentOutcome.Rejected(begun.reason)
    }

    // 1단계: 저장
    fun begin(command: StartPaymentCommand): PaymentBegin =
        transactions.beginPayment(command.userId, command.holdId, command.requestKey)

    // 2단계: PG 호출. 1단계가 돌려준 값만 써서 DB를 읽지 않는다.
    fun requestPg(started: PaymentBegin.Started): PgResponse =
        gateway.pay(started.attemptId, started.pgIdempotencyKey, started.amount)

    // 3단계: 결과 반영
    fun applyResult(started: PaymentBegin.Started, response: PgResponse): PaymentOutcome =
        transactions.applyPaymentResult(started.holdId, started.attemptId, resultOf(response, started.attemptId))
}
