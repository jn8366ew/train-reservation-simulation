package com.example.trainreservation.payment.domain

import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

@Entity
@Table(name = "payment_attempt")
class PaymentAttempt(
    val holdId: Long,
    val requestKey: String,
    // 명세 11절: 같은 시도의 재전송에는 항상 같은 키와 금액을 쓴다. 그래서 둘 다 val이다.
    val pgIdempotencyKey: String,
    val amount: Long,
    @Enumerated(EnumType.STRING)
    var status: PaymentAttemptStatus,
    val createdAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
}
