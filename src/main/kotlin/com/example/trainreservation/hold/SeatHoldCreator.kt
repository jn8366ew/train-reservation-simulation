package com.example.trainreservation.hold

import com.example.trainreservation.train.GradeUnitPrices
import com.example.trainreservation.train.SeatGrade
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionAspectSupport
import java.sql.ResultSet
import java.time.Clock
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

// 명세 8절 선점 생성(ADR 0013). 트랜잭션을 걸지 않는 조정 메서드다. 형식 검증(판정 1)은 HoldService가 먼저 했다.
// 읽기 단계와 쓰기 트랜잭션은 별도 빈의 메서드다. 같은 빈 안의 호출은 프록시를 거치지 않아 @Transactional이 적용되지 않는다.
// 읽기가 끝나 연결을 돌려준 뒤에 쓰기를 부른다. 요청 하나가 두 연결을 겹쳐 쥐지 않는다.
@Component
class SeatHoldCreator(
	private val reads: HoldCreationReads,
	private val writes: HoldCreationWrites,
) : HoldCreator {

	override fun create(userId: String, trainId: Long, seats: List<SeatNumber>, requestKey: String): HoldCreation {
		val snapshot = reads.read(userId, trainId, requestKey, seats)
		// 판정 2: 기존 선점 판정을 열차·좌석 존재와 한도·점유보다 먼저 한다.
		snapshot.existing?.let { return matchExisting(it.hold, it.seats, trainId, seats) }
		// 판정 3: 쓰기 트랜잭션은 열차 없음을 판정하지 않는다. 없는 열차로 저장하면 외래 키 오류가 난다.
		val unitPrices = snapshot.unitPrices ?: return HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND)
		// 판정 4: 형식 검증에서 중복을 걸렀으므로 찾은 행 수만 비교하면 된다.
		if (snapshot.seats.size != seats.size) return HoldCreation.Rejected(HoldRejection.INVALID_SEATS)
		// 판정 5, 6은 쓰기 트랜잭션에서만 한다. 금액은 새 선점을 저장하는 경로에서만 계산한다.
		// 금액은 요청한 좌석의 등급별 단가 합이다(명세 8절 쓰기 2번). 판정 4를 통과했으므로 snapshot.seats가 요청한 좌석 전부다.
		// 단가는 바뀌지 않아 락 없이 읽은 값을 쓴다(명세 2절).
		val amount = snapshot.seats.sumOf { unitPrices.of(it.grade) }
		return writes.create(userId, trainId, seats, snapshot.seats.map { it.id }, requestKey, amount = amount)
	}
}

// 읽기 단계가 읽은 값. existing은 문장 1에서 만든 사본이고 영속성 컨텍스트에 붙어 있지 않다.
// unitPrices가 null이면 열차가 없다. seats는 요청한 좌석 가운데 그 열차에 있는 것이고, 문장 2를 읽지 않았으면 비어 있다.
class HoldCreationSnapshot(
	val existing: ExistingHold?,
	val unitPrices: GradeUnitPrices?,
	val seats: List<SeatRow>,
)

class ExistingHold(val hold: Hold, val seats: List<SeatNumber>)

// 명세 8절 판정 4에서 얻는 좌석의 id와 등급. 등급은 금액 계산에서 그 좌석의 단가를 고르는 데 쓴다.
class SeatRow(val id: Long, val grade: SeatGrade)

@Component
class HoldCreationReads(
	private val jdbc: NamedParameterJdbcTemplate,
) {

	// 명세 8절 읽기 단계: 행 잠금과 권고 락을 요청하지 않는 읽기 전용 트랜잭션이고, 데이터를 변경하지 않는다.
	// 두 문장은 다른 스냅샷이다. 읽기 단계는 한도와 점유를 판정하지 않으므로 나눠 읽어도 재전송이 그것으로 거절되지 않는다.
	@Transactional(readOnly = true)
	fun read(userId: String, trainId: Long, requestKey: String, seats: List<SeatNumber>): HoldCreationSnapshot {
		val first = jdbc.queryForObject(
			EXISTING_AND_TRAIN,
			mapOf("userId" to userId, "trainId" to trainId, "requestKey" to requestKey),
		) { row, _ -> HoldCreationSnapshot(existingHold(row, userId, requestKey), unitPrices(row), emptyList()) }!!
		if (first.existing != null || first.unitPrices == null) return first

		val found = jdbc.query(
			SEATS,
			mapOf("trainId" to trainId, "numbers" to seats.map { it.toString() }),
		) { row, _ -> SeatRow(row.getLong("id"), SeatGrade.valueOf(row.getString("grade"))) }
		return HoldCreationSnapshot(existing = null, unitPrices = first.unitPrices, seats = found)
	}

	private companion object {
		// 문장 1. 한 행짜리 출발점(select 1)에 기존 선점과 열차를 왼쪽 조인한다. 열차가 없어도 행이 하나 나와,
		// 같은 사용자와 요청 키의 기존 선점을 돌려줄 수 있다(판정 2가 3보다 앞). 열차에서 출발하면 행이 나오지 않는다.
		// 기존 선점은 사용자와 요청 키로만 찾고, 요청받은 열차로 좁히지 않는다.
		// 기존 선점의 좌석 번호를 같은 문장에서 읽는다. 선점과 그 좌석 연결은 한 트랜잭션으로 커밋되므로 선점이 보이면 연결도 보인다.
		// 반환 뒤에도 연결이 남으므로(명세 I1 (다)) 활성 여부로 거르지 않는다.
		val EXISTING_AND_TRAIN = """
			select h.id as hold_id, h.train_id as hold_train_id, h.seats as hold_seats, h.amount as hold_amount, h.status as hold_status,
			       h.expires_at as hold_expires_at, h.current_attempt_id as hold_current_attempt_id,
			       array(select s.car || s.no from hold_seat hs join seat s on s.id = hs.seat_id where hs.hold_id = h.id) as hold_seat_numbers,
			       t.unit_price, t.first_class_unit_price
			from (select 1) as one
			left join hold h on h.user_id = :userId and h.request_key = :requestKey
			left join train t on t.id = :trainId
		""".trimIndent()

		// 문장 2. 열차가 있고 기존 선점이 없을 때만 읽는다. 좌석 번호 목록은 NamedParameterJdbcTemplate이 자리표시자로 펼친다.
		val SEATS = """
			select id, grade from seat
			where train_id = :trainId and car || no in (:numbers)
		""".trimIndent()
	}
}

private fun ResultSet.getNullableLong(column: String): Long? = getObject(column, java.lang.Long::class.java)?.toLong()

// 읽기 단계 문장 1의 열차 단가 두 열. 열차가 없으면 왼쪽 조인이라 둘 다 null이다. 두 열 모두 not null이라 하나만 null인 경우는 없다.
private fun unitPrices(row: ResultSet): GradeUnitPrices? =
	row.getNullableLong("unit_price")?.let { standard -> GradeUnitPrices(standard, row.getLong("first_class_unit_price")) }

// 읽기 단계 문장 1의 hold_ 열로 기존 선점의 사본과 그 좌석 번호를 만든다. 영속성 컨텍스트에 붙어 있지 않다.
private fun existingHold(row: ResultSet, userId: String, requestKey: String): ExistingHold? =
	row.getNullableLong("hold_id")?.let { holdId ->
		val hold = Hold(
			trainId = row.getLong("hold_train_id"),
			userId = userId,
			seats = row.getInt("hold_seats"),
			amount = row.getLong("hold_amount"),
			status = HoldStatus.valueOf(row.getString("hold_status")),
			expiresAt = row.getObject("hold_expires_at", OffsetDateTime::class.java).toInstant(),
			requestKey = requestKey,
			currentAttemptId = row.getNullableLong("hold_current_attempt_id"),
		).also { it.id = holdId }
		@Suppress("UNCHECKED_CAST")
		val numbers = (row.getArray("hold_seat_numbers").array as Array<String>)
			.map { checkNotNull(parseSeatNumber(it)) { "저장된 좌석 번호가 정규형이 아니다: $it" } }
			.sorted()
		ExistingHold(hold, numbers)
	}

@Component
class HoldCreationWrites(
	private val holds: HoldRepository,
	private val jdbc: NamedParameterJdbcTemplate,
	private val clock: Clock,
	private val properties: ReservationProperties,
) {

	// 명세 8절 쓰기 트랜잭션: 권고 락 → 저장 → 합계 → 좌석 연결 삽입. 열차 없음과 좌석 존재는 읽기 단계의 판정에 기댄다.
	// 열차 행을 잠그거나 바꾸지 않는다.
	@Transactional
	fun create(
		userId: String,
		trainId: Long,
		seats: List<SeatNumber>,
		seatIds: List<Long>,
		requestKey: String,
		amount: Long,
	): HoldCreation {
		// 명세 8절: 같은 사용자·열차의 합계를 보호 아래에서 읽으려고 권고 락을 먼저 얻는다.
		// 합계와 다른 문장으로 둔다. 한 문장이면 합계의 스냅샷이 락을 얻기 전에 잡힐 수 있다(ADR 0009).
		// 키가 겹치는 다른 사용자·열차는 서로 기다릴 뿐이고 결과는 바뀌지 않는다.
		holds.lockUserTrain(userId.hashCode(), trainId.toInt())

		// 만료 시각은 생성 때 한 번 정한다(ADR 0002 결정 2). DB가 보존하는 해상도(1µs)로 잘라 확정해,
		// 저장한 값과 첫 응답이 같고 재전송·단건 조회도 같은 값을 주게 한다.
		val expiresAt = clock.instant().plus(properties.holdDuration).truncatedTo(ChronoUnit.MICROS)

		// 명세 8절: 저장을 검사보다 먼저 한다. 같은 요청 키의 동시 요청이 고유 제약에서 판정되게 한다.
		// IDENTITY라 즉시 INSERT된다. 그래서 아래 좌석 연결의 외래 키가 이 선점을 가리킬 수 있다.
		val hold = holds.save(
			Hold(
				trainId = trainId,
				userId = userId,
				// 결정 17: DB에는 좌석 수를 둔다. 한도 합계(I2)가 이 값으로 센다.
				seats = seats.size,
				// 명세 8절 쓰기 트랜잭션 2: 금액은 저장할 때 기록한다. 확보 뒤에 다시 써넣지 않는다.
				amount = amount,
				status = HoldStatus.ACTIVE,
				expiresAt = expiresAt,
				requestKey = requestKey,
			),
		)

		// 방금 저장한 선점이 합계에 들어 있으므로 요청 좌석 수를 더하지 않는다.
		val owned = holds.sumSeats(userId, trainId, SEAT_OWNING_STATUSES)
		if (owned > properties.userSeatLimit) return rejectAndRollback(HoldRejection.USER_LIMIT_EXCEEDED)

		// 명세 8절 쓰기 트랜잭션 4: 이미 활성 연결이 있는 좌석은 건너뛰므로, 들어간 행 수가 모자라면 점유다.
		// JpaTransactionManager가 같은 연결을 NamedParameterJdbcTemplate에 넘기므로 이 삽입은 선점 저장과 함께 커밋·롤백된다.
		val inserted = jdbc.update(INSERT_LINKS, mapOf("holdId" to hold.id!!, "seatIds" to seatIds))
		if (inserted != seatIds.size) return rejectAndRollback(HoldRejection.SEAT_TAKEN)

		return HoldCreation.Created(hold, seats)
	}

	// 거절은 반환값으로 알리므로 정상 반환이 된다. 저장한 선점과 이미 넣은 좌석 연결이 커밋되지 않게 롤백만 표시한다.
	// 이 트랜잭션이 가장 바깥이어야 예외 없이 롤백된다(HoldService.create의 주석).
	private fun rejectAndRollback(reason: HoldRejection): HoldCreation {
		TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
		return HoldCreation.Rejected(reason)
	}

	private companion object {
		// 명세 8절: 좌석 id 오름차순으로 한 문장에 넣는다. 교착을 피하기 위해서다.
		// on conflict의 대상은 V3의 부분 고유 인덱스(seat_id where active)다.
		val INSERT_LINKS = """
			insert into hold_seat (hold_id, seat_id, active)
			select :holdId, s.id, true from seat s
			where s.id in (:seatIds)
			order by s.id
			on conflict (seat_id) where active do nothing
		""".trimIndent()
	}
}
