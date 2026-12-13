package com.example.trainreservation.payment.service

import com.example.trainreservation.config.PaymentRecoveryProperties
import com.example.trainreservation.payment.gateway.PaymentGateway
import com.example.trainreservation.payment.transaction.PaymentCommandTransactions
import com.example.trainreservation.payment.transaction.PaymentQueryTransactions
import org.springframework.stereotype.Service
import java.time.Clock

// 명세 10절 복구 규칙. 트랜잭션을 걸지 않는다. 명세 9절: PG 호출은 DB 트랜잭션 밖에서 하고, 결과 반영은 시도마다 따로 커밋한다.
@Service
class PaymentRecoveryService(
    private val queries: PaymentQueryTransactions,
    private val commands: PaymentCommandTransactions,
    private val gateway: PaymentGateway,
    private val properties: PaymentRecoveryProperties,
    private val clock: Clock,
) {

    // 재요청한 시도 수를 돌려준다. 반영으로 상태가 바뀐 수가 아니다(실험 4 문서 4절).
    // 한 시도에서 예외가 나면 이번 실행의 나머지는 처리하지 않는다. 다음 실행이 다시 집는다(실험 4 문서 6절 한계).
    fun recoverPayments(): Int {
        val pendingBefore = clock.instant().minus(properties.pendingRecoveryThreshold)
        val targets = queries.findRecoveryTargets(pendingBefore)
        targets.forEach { target ->
            // 명세 9절: 저장된 키와 금액을 그대로 보낸다. 다시 계산하지 않는다. 새 결제 시도를 만들지 않는다.
            val response = gateway.pay(target.attemptId, target.pgIdempotencyKey, target.amount)
            // 명세 8절: 반영은 결제 시작의 결과 반영과 같은 경로다. 조회 뒤 이미 확정됐으면 현재 상태를 보고 바꾸지 않는다.
            commands.applyPaymentResult(target.holdId, target.attemptId, resultOf(response, target.attemptId))
        }
        return targets.size
    }
}
