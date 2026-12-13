package com.example.trainreservation.payment.repository

import com.example.trainreservation.payment.domain.PaymentAttempt
import com.example.trainreservation.payment.domain.PaymentAttemptStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant

interface PaymentAttemptRepository : JpaRepository<PaymentAttempt, Long> {
    fun findByHoldIdAndRequestKey(holdId: Long, requestKey: String): PaymentAttempt?

    fun findByHoldId(holdId: Long): List<PaymentAttempt>

    // 명세 1절, 10절: 만든 시각이 pendingBefore(지금 − PENDING 복구 기준)와 같거나 앞인 PENDING과 모든 UNKNOWN
    @Query(
        """
		select a from PaymentAttempt a
		where (a.status = :pending and a.createdAt <= :pendingBefore) or a.status = :unknown
		order by a.id
		""",
    )
    fun findRecoveryTargets(
        pendingBefore: Instant,
        pending: PaymentAttemptStatus,
        unknown: PaymentAttemptStatus,
    ): List<PaymentAttempt>
}
