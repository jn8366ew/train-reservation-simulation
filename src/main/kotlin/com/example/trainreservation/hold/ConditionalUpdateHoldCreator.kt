package com.example.trainreservation.hold

import com.example.trainreservation.train.TrainRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionAspectSupport
import java.sql.ResultSet
import java.time.Clock
import java.time.OffsetDateTime

// 명세 8절의 조건부 UPDATE 방식이다(ADR 0009). 트랜잭션을 걸지 않는 조정 메서드다.
// 읽기 단계와 쓰기 트랜잭션은 별도 빈의 메서드다. 같은 빈 안의 호출은 프록시를 거치지 않아 @Transactional이 적용되지 않는다.
// 읽기가 끝나 연결을 돌려준 뒤에 쓰기를 부른다. 요청 하나가 두 연결을 겹쳐 쥐지 않는다.
@Component
@ConditionalOnProperty(name = ["reservation.hold-creation"], havingValue = "conditional-update")
class ConditionalUpdateHoldCreator(
	private val reads: ConditionalUpdateReads,
	private val writes: ConditionalUpdateWrites,
	private val properties: ReservationProperties,
) : HoldCreator {

	override fun create(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation {
		if (seats <= 0) return HoldCreation.Rejected(HoldRejection.INVALID_SEATS)

		val snapshot = reads.read(userId, trainId, requestKey)
		// 명세 8절 읽기 단계 1: 기존 선점 판정을 재고·한도 거절보다 먼저 한다.
		snapshot.existing?.let { return matchExisting(it, trainId, seats) }
		// 읽기 단계 2: 쓰기 트랜잭션은 열차 없음을 판정하지 않는다. 없는 열차로 저장하면 외래 키 오류가 난다.
		val available = snapshot.availableSeats ?: return HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND)
		// 읽기 단계 3, 4: 아직 저장하지 않았으므로 한도는 기존 보유 합계에 요청 수량을 더해 본다.
		if (available < seats) {
			return if (snapshot.ownedSeats + seats > properties.userSeatLimit) HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED)
			else HoldCreation.Rejected(HoldRejection.NOT_ENOUGH_SEATS)
		}
		// 읽기 단계 5: 통과는 저장을 허용하는 것이 아니다. 쓰기 트랜잭션이 보호 아래에서 다시 검사한다.
		return writes.create(userId, trainId, seats, requestKey)
	}
}

// 읽기 단계가 한 문장으로 읽은 값. existing은 그 문장에서 만든 사본이고 영속성 컨텍스트에 붙어 있지 않다.
// availableSeats가 null이면 열차가 없다.
class HoldCreationSnapshot(
	val existing: Hold?,
	val availableSeats: Int?,
	val ownedSeats: Long,
)

@Component
@ConditionalOnProperty(name = ["reservation.hold-creation"], havingValue = "conditional-update")
class ConditionalUpdateReads(
	private val jdbc: NamedParameterJdbcTemplate,
) {

	// 명세 8절 읽기 단계: 행 잠금과 권고 락을 요청하지 않는 읽기 한 문장이고, 데이터를 변경하지 않는다.
	// 한 문장이 한 스냅샷이다. 같은 요청 키의 동시 생성은 선점과 차감을 함께 커밋하므로, 차감이 보이면 그 선점도 보인다.
	@Transactional(readOnly = true)
	fun read(userId: String, trainId: Long, requestKey: String): HoldCreationSnapshot =
		jdbc.queryForObject(
			READ,
			mapOf(
				"userId" to userId,
				"trainId" to trainId,
				"requestKey" to requestKey,
				"statuses" to SEAT_OWNING_STATUSES.map { it.name },
			),
		) { row, _ -> snapshot(row, userId, requestKey) }!!

	private fun snapshot(row: ResultSet, userId: String, requestKey: String): HoldCreationSnapshot =
		HoldCreationSnapshot(
			existing = existingHold(row, userId, requestKey),
			availableSeats = row.getObject("available_seats", Integer::class.java)?.toInt(),
			ownedSeats = row.getLong("owned_seats"),
		)

	private companion object {
		// 한 행짜리 출발점(select 1)에 기존 선점과 열차를 왼쪽 조인한다. 열차가 없어도 행이 하나 나와,
		// 같은 사용자와 요청 키의 기존 선점을 돌려줄 수 있다(판정 순서 1이 2보다 앞). 열차에서 출발하면 행이 나오지 않는다.
		// 기존 선점은 사용자와 요청 키로만 찾고, 요청받은 열차로 좁히지 않는다.
		val READ = """
			select h.id as hold_id, h.train_id as hold_train_id, h.seats as hold_seats, h.status as hold_status,
			       h.expires_at as hold_expires_at, h.current_attempt_id as hold_current_attempt_id,
			       t.available_seats,
			       (select coalesce(sum(o.seats), 0) from hold o
			         where o.user_id = :userId and o.train_id = :trainId and o.status in (:statuses)) as owned_seats
			from (select 1) as one
			left join hold h on h.user_id = :userId and h.request_key = :requestKey
			left join train t on t.id = :trainId
		""".trimIndent()
	}
}

// 읽기 단계 문장의 hold_ 열로 기존 선점의 사본을 만든다. 영속성 컨텍스트에 붙어 있지 않다. Redis 방식의 읽기 단계도 같은 열을 읽는다.
internal fun existingHold(row: ResultSet, userId: String, requestKey: String): Hold? =
	row.getObject("hold_id", java.lang.Long::class.java)?.let { holdId ->
		Hold(
			trainId = row.getLong("hold_train_id"),
			userId = userId,
			seats = row.getInt("hold_seats"),
			status = HoldStatus.valueOf(row.getString("hold_status")),
			expiresAt = row.getObject("hold_expires_at", OffsetDateTime::class.java).toInstant(),
			requestKey = requestKey,
			currentAttemptId = row.getObject("hold_current_attempt_id", java.lang.Long::class.java)?.toLong(),
		).also { it.id = holdId.toLong() }
	}

@Component
@ConditionalOnProperty(name = ["reservation.hold-creation"], havingValue = "conditional-update")
class ConditionalUpdateWrites(
	private val trains: TrainRepository,
	private val holds: HoldRepository,
	private val clock: Clock,
	private val properties: ReservationProperties,
) {

	// 명세 8절 쓰기 트랜잭션: 권고 락 → 저장 → 합계 → 조건부 차감. 열차 없음은 읽기 단계의 판정에 기댄다.
	@Transactional
	fun create(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation {
		// 명세 8절: 같은 사용자·열차의 합계를 보호 아래에서 읽으려고 권고 락을 먼저 얻는다.
		// 합계와 다른 문장으로 둔다. 한 문장이면 합계의 스냅샷이 락을 얻기 전에 잡힐 수 있다(ADR 0009).
		// 키가 겹치는 다른 사용자·열차는 서로 기다릴 뿐이고 결과는 바뀌지 않는다.
		holds.lockUserTrain(userId.hashCode(), trainId.toInt())

		// 명세 8절: 저장을 검사보다 먼저 한다. 같은 요청 키의 동시 요청이 고유 제약에서 판정되게 한다.
		val hold = holds.save(
			Hold(
				trainId = trainId,
				userId = userId,
				seats = seats,
				status = HoldStatus.ACTIVE,
				expiresAt = clock.instant().plus(properties.holdDuration),
				requestKey = requestKey,
			),
		)

		// 방금 저장한 선점이 합계에 들어 있으므로 요청 수량을 더하지 않는다.
		val owned = holds.sumSeats(userId, trainId, SEAT_OWNING_STATUSES)
		if (owned > properties.userSeatLimit) return rejectAndRollback(HoldRejection.USER_LIMIT_EXCEEDED)
		if (trains.decrementIfAvailable(trainId, seats) == 0) return rejectAndRollback(HoldRejection.NOT_ENOUGH_SEATS)

		return HoldCreation.Created(hold)
	}

	// 거절은 반환값으로 알리므로 정상 반환이 된다. 저장한 선점이 커밋되지 않게 롤백만 표시한다.
	// 이 트랜잭션이 가장 바깥이어야 예외 없이 롤백된다(HoldService.create의 주석).
	private fun rejectAndRollback(reason: HoldRejection): HoldCreation {
		TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
		return HoldCreation.Rejected(reason)
	}
}
