package com.example.trainreservation.payment.service

import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.dto.result.PaymentBegin
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.gateway.SuspendingPaymentGateway
import com.example.trainreservation.payment.transaction.PaymentCommandTransactions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Service

// ADR 0012: 결제 시작의 coroutine 경로. 세 단계(명세 9절)와 두 트랜잭션은 PaymentCommandService와 같고, PG를 기다리는 동안 스레드를 붙잡지 않는다.
// 트랜잭션은 PaymentCommandTransactions의 일반 함수 안에서만 열고 닫는다. suspend 함수에는 @Transactional을 붙이지 않는다(JPA 트랜잭션 관리자).
@Service
@ConditionalOnProperty(name = ["payment.start-model"], havingValue = "coroutine")
class CoroutinePaymentService(
    private val transactions: PaymentCommandTransactions,
    private val gateway: SuspendingPaymentGateway,
) {

    suspend fun startPayment(command: StartPaymentCommand): PaymentOutcome {
        val (userId, holdId, requestKey) = command
        // Spring MVC는 suspend 핸들러를 Dispatchers.Unconfined로 시작한다.
        // 블로킹 트랜잭션이 요청 스레드나 HTTP 클라이언트 스레드에서 돌지 않게 IO 디스패처를 명시한다.
        val begun = withContext(Dispatchers.IO) {
            stage("저장 시작", holdId)
            transactions.beginPayment(userId, holdId, requestKey).also { stage("저장 끝", holdId) }
        }
        return when (begun) {
            is PaymentBegin.Started -> {
                stage("PG 호출 시작", holdId)
                val response = gateway.payAwait(begun.attemptId, begun.pgIdempotencyKey, begun.amount)
                stage("PG 재개", holdId)
                // 결과를 얻어 반영 구간에 진입한 뒤에는 요청 취소만으로 반영을 중단하지 않는다(ADR 0012).
                withContext(NonCancellable + Dispatchers.IO) {
                    stage("결과 반영 시작", holdId)
                    transactions.applyPaymentResult(begun.holdId, begun.attemptId, resultOf(response, begun.attemptId))
                        .also { stage("결과 반영 끝", holdId) }
                }
            }

            is PaymentBegin.Existing -> begun.outcome

            is PaymentBegin.Rejected -> PaymentOutcome.Rejected(begun.reason)
        }
    }
}

private val log = LoggerFactory.getLogger(CoroutinePaymentService::class.java)

// ADR 0012 관측용 기록: 단계마다 어느 스레드에서 돌았는지 남긴다. 기본 로그 형식은 스레드 이름을 15자로 자르므로 이름 전체를 본문에 넣는다.
// 동작은 바꾸지 않는다. 기본 수준에서는 찍히지 않고, 관측 때 이 클래스만 DEBUG로 켠다.
private fun stage(name: String, holdId: Long) {
    if (log.isDebugEnabled) log.debug("단계 {} 선점 {} 스레드 {}", name, holdId, Thread.currentThread().name)
}
