package com.example.trainreservation.payment

import com.example.trainreservation.hold.PaymentAttemptStatus
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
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
	fun findRecoveryTargets(pendingBefore: Instant, pending: PaymentAttemptStatus, unknown: PaymentAttemptStatus): List<PaymentAttempt>
}

@Entity
@Table(name = "reservation")
class Reservation(
	val holdId: Long,
	val createdAt: Instant,
) {
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	var id: Long? = null
}

interface ReservationRepository : JpaRepository<Reservation, Long> {
	fun findByHoldId(holdId: Long): Reservation?

	// 명세 4절: 내 예약 조회는 다른 사용자의 예약을 돌려주지 않는다. 선점의 사용자로 고른다.
	@Query("select r from Reservation r join Hold h on h.id = r.holdId where h.userId = :userId order by r.id")
	fun findByUserId(userId: String): List<Reservation>
}
