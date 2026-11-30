package com.example.trainreservation.hold

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import java.time.Instant

@Entity
@Table(name = "hold")
class Hold(
	val trainId: Long,
	val userId: String,
	val seats: Int,
	@Enumerated(EnumType.STRING)
	var status: HoldStatus,
	// 명세 I3: 만료 시각은 만든 뒤 바뀌지 않는다. val은 코드의 대입을, updatable = false는 UPDATE 문에 실리는 것을 막는다.
	@Column(updatable = false)
	val expiresAt: Instant,
	val requestKey: String,
	var currentAttemptId: Long? = null,
) {
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	var id: Long? = null
}

interface HoldRepository : JpaRepository<Hold, Long> {

	fun findByUserIdAndRequestKey(userId: String, requestKey: String): Hold?

	// 명세 8절: 기존 선점을 바꾸는 처리는 선점 행을 먼저 잠근다.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select h from Hold h where h.id = :id")
	fun findByIdForUpdate(id: Long): Hold?

	// 후보만 고른다. 실제 판정은 선점마다 락을 얻은 뒤 다시 한다.
	@Query("select h.id from Hold h where h.status = :status and h.expiresAt <= :now order by h.id")
	fun findIdsExpiredAt(status: HoldStatus, now: Instant): List<Long>

	@Query(
		"""
		select coalesce(sum(h.seats), 0) from Hold h
		where h.userId = :userId and h.trainId = :trainId and h.status in :statuses
		""",
	)
	fun sumSeats(userId: String, trainId: Long, statuses: Collection<HoldStatus>): Long
}
