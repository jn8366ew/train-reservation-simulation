package com.example.trainreservation.hold

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionAspectSupport
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Clock
import java.util.UUID

// 명세 8절의 Redis 방식이다(ADR 0010). 트랜잭션을 걸지 않는 조정 메서드다.
// 읽기 단계와 쓰기 트랜잭션은 별도 빈의 메서드다(조건부 UPDATE 방식과 같은 이유: 같은 빈 안의 호출에는 @Transactional이 적용되지 않는다).
// 순서: 수량 검증 → 읽기 단계 → Redis 확보 → 쓰기 트랜잭션 → 완료 결과의 분류 → (롤백 완료면) 되돌림.
@Component
@ConditionalOnProperty(name = ["reservation.hold-creation"], havingValue = "redis")
class RedisHoldCreator(
	private val reads: RedisHoldReads,
	private val writes: RedisHoldWrites,
	private val store: RedisSeatStore,
	private val properties: ReservationProperties,
) : HoldCreator {

	override fun create(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation {
		// ADR 0010 되돌림의 판단, 전제 1: 쓰기 트랜잭션이 최상위여야 완료 통지가 실제 완료에서 온다. 확보하기 전에 확인한다.
		check(!TransactionSynchronizationManager.isActualTransactionActive()) { "Redis 방식의 선점 생성은 트랜잭션 밖에서 불러야 한다" }
		// 명세 8절: 수량 검증은 읽기 단계보다 먼저다. 0 이하의 수량이 스크립트에 닿으면 인자 오류로 신뢰 표시가 지워진다.
		if (seats <= 0) return HoldCreation.Rejected(HoldRejection.INVALID_SEATS)

		val snapshot = reads.read(userId, trainId, requestKey)
		// 읽기 단계 1: 기존 선점 판정을 확보보다 먼저 한다. R이 0이어도 재전송에는 기존 선점을 돌려준다.
		snapshot.existing?.let { return matchExisting(it, trainId, seats) }
		// 읽기 단계 2: 열차 확인을 확보보다 먼저 한다. 없는 열차는 Redis에서 재고 키 없음이 되어 응답이 503으로 바뀐다.
		if (!snapshot.trainExists) return HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND)

		// 요청마다 새 실행 번호를 만든다(R2). 되돌림은 이 실행 번호로만 한다.
		val execution = UUID.randomUUID()
		reserve(execution, trainId, seats, snapshot.ownedSeats)?.let { return it }
		return writeAndSettle(execution, userId, trainId, seats, requestKey)
	}

	// 확보됐으면 null, 아니면 응답할 거절을 돌려준다. 확보하지 못했거나 결과를 모르면 DB에 쓰지 않는다(명세 8절).
	private fun reserve(execution: UUID, trainId: Long, seats: Int, ownedSeats: Long): HoldCreation.Rejected? {
		val result = try {
			store.reserve(execution, trainId, seats)
		} catch (e: SeatStoreScriptError) {
			// 접근 빈이 이미 보조 삭제를 시도하고 기록했다.
			return unavailable()
		} catch (e: DataAccessException) {
			// 시간 초과와 연결 실패. 확보 여부는 보류한다(결과 불명).
			log.warn("Redis 확보의 결과를 모른다. DB에 쓰지 않는다: execution={}", execution, e)
			return unavailable()
		}
		return when (result) {
			RedisStockResult.Reserved -> null
			// 명세 8절: DB를 다시 조회하지 않는다. 읽기 단계의 보유 합계는 거절 사유를 고르는 데만 쓴다.
			RedisStockResult.NotEnough ->
				if (ownedSeats + seats > properties.userSeatLimit) HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED)
				else HoldCreation.Rejected(HoldRejection.NOT_ENOUGH_SEATS)
			RedisStockResult.NoStockKey, RedisStockResult.Untrusted -> unavailable()
			// 새 실행 번호라 나올 수 없는 결과다.
			RedisStockResult.AlreadyUndone, RedisStockResult.ArgumentMismatch -> {
				log.error("새 실행 번호의 확보가 예상 밖 결과다({}): execution={}", result, execution)
				unavailable()
			}
		}
	}

	// ADR 0010 "되돌림의 판단": 프록시 호출을 빠져나온 뒤(정상 반환이든 예외든) 완료 기록으로 분류한다.
	private fun writeAndSettle(execution: UUID, userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation {
		// 기록 객체는 실행마다 새로 만들어 인자로 넘긴다. ThreadLocal을 쓰지 않는다.
		val completion = WriteCompletion(execution)
		val result = try {
			writes.create(userId, trainId, seats, requestKey, completion)
		} catch (e: RuntimeException) {
			when (completion.outcome()) {
				// 응답은 예외에 따른다. 그대로 다시 던져 HoldService의 고유 제약 처리가 지금대로 동작하게 한다.
				WriteOutcome.ROLLED_BACK -> {
					logRolledBack(execution, completion)
					undoAfterRollback(execution)
					throw e
				}
				// 커밋된 뒤의 예외다. 확보를 유지한다.
				WriteOutcome.COMMITTED -> throw e
				WriteOutcome.UNKNOWN -> throw outcomeUnknown(execution, completion, e)
			}
		}
		return when (completion.outcome()) {
			WriteOutcome.COMMITTED -> result
			// 롤백만 표시하고 정상 반환한 거절이다. 응답은 그 거절이다.
			WriteOutcome.ROLLED_BACK -> {
				logRolledBack(execution, completion)
				undoAfterRollback(execution)
				result
			}
			WriteOutcome.UNKNOWN -> throw outcomeUnknown(execution, completion, null)
		}
	}

	// 관측용 기록이다(10-1d). 프록시를 빠져나온 뒤에 찍히므로 콜백이 불린 시점의 증거는 WriteCompletion의 debug 기록이다.
	private fun logRolledBack(execution: UUID, completion: WriteCompletion) {
		log.debug("쓰기 트랜잭션을 롤백 완료로 분류했다. 되돌림을 부른다: execution={}, {}", execution, completion.describe())
	}

	// ADR 0010 "되돌림의 결과". 롤백 완료로 분류한 뒤에만 부른다. 다시 부르지 않는다.
	// 원래의 DB 결과나 예외를 덮어쓰지 않게 이 함수는 예외를 내보내지 않는다(되돌림의 예외도, 신뢰 표시 삭제의 실패도).
	internal fun undoAfterRollback(execution: UUID) {
		val result = try {
			store.undo(execution)
		} catch (e: RuntimeException) {
			log.error("되돌림이 실패했다. 다시 부르지 않는다. 반영 여부를 확정할 수 없다: execution={}", execution, e)
			return
		}
		when (result) {
			// 되돌림 완료는 Lettuce가 다시 보낸 명령이 먼저 반영된 경우에도 온다. 정상이다.
			RedisStockResult.Undone, RedisStockResult.AlreadyUndone -> Unit
			// 같은 실행의 확보됨을 확인한 뒤라 예상 밖의 상태다. 삭제의 성공 여부는 invalidate가 기록한다.
			RedisStockResult.NoRecord, RedisStockResult.NoStockKey -> {
				log.error("확보를 확인한 실행의 되돌림이 예상 밖 결과다({}). 신뢰 표시 삭제를 시도한다: execution={}", result, execution)
				store.invalidate()
			}
			RedisStockResult.Untrusted -> log.warn("되돌림을 하지 못했다(믿을 수 없음): execution={}", execution)
		}
	}

	private fun unavailable() = HoldCreation.Rejected(HoldRejection.SEAT_STORE_UNAVAILABLE)

	private fun outcomeUnknown(execution: UUID, completion: WriteCompletion, cause: Throwable?): HoldCreationOutcomeUnknownException {
		log.error("선점 생성 트랜잭션의 결과를 모른다. 확보를 유지한다: execution={}, {}", execution, completion.describe(), cause)
		return HoldCreationOutcomeUnknownException(execution, cause)
	}

	private companion object {
		private val log = LoggerFactory.getLogger(RedisHoldCreator::class.java)
	}
}

// 결과 불명으로 분류해 확보를 유지하고 500으로 끝낸다(명세 8절 분류 표).
// 원래 예외를 그대로 던지지 않는 이유: 고유 제약 위반이면 HoldService가 기존 선점의 응답으로 바꾼다. 커밋 단계의 위반은 결과 불명이어야 한다.
class HoldCreationOutcomeUnknownException(execution: UUID, cause: Throwable?) :
	RuntimeException("선점 생성 트랜잭션의 결과를 모른다: execution=$execution", cause)

enum class WriteOutcome { COMMITTED, ROLLED_BACK, UNKNOWN }

// ADR 0010 "되돌림의 판단": 쓰기 트랜잭션의 beforeCommit 호출 여부와 afterCompletion의 상태를 적는다.
// 콜백에서는 기록만 한다. DB 작업을 하지 않는다(전제 4). 실행 번호는 기록을 식별하는 데만 쓴다.
class WriteCompletion(private val execution: UUID) : TransactionSynchronization {
	private var beforeCommitCalled = false
	private var completionStatus: Int? = null

	override fun beforeCommit(readOnly: Boolean) {
		beforeCommitCalled = true
	}

	override fun afterCompletion(status: Int) {
		completionStatus = status
		// 콜백이 불린 시점을 다른 로그(롤백 응답, 연결 반환)와 나란히 보려고 남긴다(10-1d 기록 2).
		log.debug("쓰기 트랜잭션의 완료 통지: execution={}, afterCompletion={}", execution, statusName(status))
	}

	// 관측용이다. 분류는 outcome()만 한다. 원래 상태가 STATUS_UNKNOWN인 경우와 통지가 없어 분류만 UNKNOWN인 경우를 구분해 보인다.
	fun describe(): String =
		"beforeCommit=$beforeCommitCalled, afterCompletion=${completionStatus?.let(::statusName) ?: NO_NOTICE}, outcome=${outcome()}"

	// 롤백 완료는 beforeCommit에 이르지 않았고 롤백 완료가 통지된 경우만이다. 콜백이 불리지 않았으면 결과 불명이다.
	fun outcome(): WriteOutcome = when {
		completionStatus == TransactionSynchronization.STATUS_COMMITTED -> WriteOutcome.COMMITTED
		completionStatus == TransactionSynchronization.STATUS_ROLLED_BACK && !beforeCommitCalled -> WriteOutcome.ROLLED_BACK
		else -> WriteOutcome.UNKNOWN
	}

	private companion object {
		private val log = LoggerFactory.getLogger(WriteCompletion::class.java)
		const val NO_NOTICE = "NONE(통지 없음)"

		fun statusName(status: Int): String = when (status) {
			TransactionSynchronization.STATUS_COMMITTED -> "STATUS_COMMITTED"
			TransactionSynchronization.STATUS_ROLLED_BACK -> "STATUS_ROLLED_BACK"
			TransactionSynchronization.STATUS_UNKNOWN -> "STATUS_UNKNOWN"
			else -> "status=$status"
		}
	}
}

// 읽기 단계가 한 문장으로 읽은 값. 잔여 수량 대신 열차의 존재만 읽는다(명세 8절 Redis 방식).
class RedisHoldSnapshot(
	val existing: Hold?,
	val trainExists: Boolean,
	val ownedSeats: Long,
)

@Component
@ConditionalOnProperty(name = ["reservation.hold-creation"], havingValue = "redis")
class RedisHoldReads(
	private val jdbc: NamedParameterJdbcTemplate,
) {

	// 명세 8절 읽기 단계: 조건부 UPDATE 방식의 읽기 단계와 같은 모양의 한 문장이다. 잠금을 요청하지 않고 데이터를 바꾸지 않는다.
	@Transactional(readOnly = true)
	fun read(userId: String, trainId: Long, requestKey: String): RedisHoldSnapshot =
		jdbc.queryForObject(
			READ,
			mapOf(
				"userId" to userId,
				"trainId" to trainId,
				"requestKey" to requestKey,
				"statuses" to SEAT_OWNING_STATUSES.map { it.name },
			),
		) { row, _ ->
			RedisHoldSnapshot(
				existing = existingHold(row, userId, requestKey),
				trainExists = row.getBoolean("train_exists"),
				ownedSeats = row.getLong("owned_seats"),
			)
		}

	private companion object {
		// 조건부 UPDATE 방식의 읽기 문장에서 t.available_seats 대신 열차의 존재를 읽는다. 출발점과 조인은 같다.
		val READ = """
			select h.id as hold_id, h.train_id as hold_train_id, h.seats as hold_seats, h.status as hold_status,
			       h.expires_at as hold_expires_at, h.current_attempt_id as hold_current_attempt_id,
			       t.id is not null as train_exists,
			       (select coalesce(sum(o.seats), 0) from hold o
			         where o.user_id = :userId and o.train_id = :trainId and o.status in (:statuses)) as owned_seats
			from (select 1) as one
			left join hold h on h.user_id = :userId and h.request_key = :requestKey
			left join train t on t.id = :trainId
		""".trimIndent()
	}
}

@Component
@ConditionalOnProperty(name = ["reservation.hold-creation"], havingValue = "redis")
class RedisHoldWrites(
	private val holds: HoldRepository,
	private val clock: Clock,
	private val properties: ReservationProperties,
) {

	// 명세 8절 쓰기 트랜잭션: 권고 락 → 저장 → 합계. 열차 재고 행을 고치지 않는다. 재고는 앞의 Redis 확보다.
	// 바깥 트랜잭션이 없어야 한다(전제 1, 조정 메서드가 확인한다). 트랜잭션을 직접 커밋·종료하지 않는다(전제 3).
	@Transactional
	fun create(userId: String, trainId: Long, seats: Int, requestKey: String, completion: WriteCompletion): HoldCreation {
		// 전제 2: 동기화를 첫 업무 SQL보다 먼저 등록한다.
		TransactionSynchronizationManager.registerSynchronization(completion)

		// 조건부 UPDATE 방식과 같은 권고 락이다. 합계와 다른 문장으로 둔다(ADR 0009).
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
		if (owned > properties.userSeatLimit) {
			// 롤백의 요청이다. 되돌릴지는 이 표시가 아니라 프록시가 끝낸 뒤의 완료 통지로 정한다.
			TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
			return HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED)
		}
		return HoldCreation.Created(hold)
	}
}
