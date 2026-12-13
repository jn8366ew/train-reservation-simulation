package com.example.trainreservation.payment.transaction

import com.example.trainreservation.payment.domain.PaymentAttemptStatus
import com.example.trainreservation.payment.dto.result.RecoveryTarget
import com.example.trainreservation.payment.repository.PaymentAttemptRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Component
class PaymentQueryTransactions(private val attempts: PaymentAttemptRepository) {

    // 명세 10절 복구 대상: 만든 시각이 pendingBefore와 같거나 앞인 PENDING과 모든 UNKNOWN. 시도 ID 오름차순이다.
    @Transactional(readOnly = true)
    fun findRecoveryTargets(pendingBefore: Instant): List<RecoveryTarget> = attempts
        .findRecoveryTargets(pendingBefore, PaymentAttemptStatus.PENDING, PaymentAttemptStatus.UNKNOWN)
        .map { RecoveryTarget(it.id!!, it.holdId, it.pgIdempotencyKey, it.amount) }
}
