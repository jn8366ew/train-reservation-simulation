package com.example.trainreservation.hold

import com.example.trainreservation.train.TrainRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionAspectSupport
import java.time.Clock

// 선점 생성의 트랜잭션 부분이다. HoldService가 트랜잭션 밖에서 부른다.
// 별도 빈으로 둔 이유: 같은 빈 안의 호출은 프록시를 거치지 않아 @Transactional이 적용되지 않는다.
@Component
class HoldTransactions(
	private val trains: TrainRepository,
	private val holds: HoldRepository,
	private val clock: Clock,
	private val properties: ReservationProperties,
) {

	@Transactional
	fun create(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation {
		if (seats <= 0) return HoldCreation.Rejected(HoldRejection.INVALID_SEATS)

		// 순차 재전송은 여기서 끝난다. 동시 요청은 이 조회에서 서로를 보지 못하고 아래 저장의 고유 제약에서 판정된다.
		holds.findByUserIdAndRequestKey(userId, requestKey)?.let { return matchExisting(it, trainId, seats) }

		val train = trains.findByIdForUpdate(trainId)
			?: return HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND)

		// 명세 8절: 저장을 검사보다 먼저 한다. 같은 요청 키의 동시 요청이 한도·재고 검사에서 거절되지 않고 고유 제약에서 판정되게 한다.
		// ID가 IDENTITY라 save()에서 INSERT가 바로 나간다.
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

		// 명세 8절: 합계는 락을 얻은 뒤에 읽는다. 방금 저장한 선점이 합계에 들어 있으므로 요청 수량을 더하지 않는다.
		val owned = holds.sumSeats(userId, trainId, SEAT_OWNING_STATUSES)
		if (owned > properties.userSeatLimit) return rejectAndRollback(HoldRejection.USER_LIMIT_EXCEEDED)
		if (train.availableSeats < seats) return rejectAndRollback(HoldRejection.NOT_ENOUGH_SEATS)

		train.availableSeats -= seats
		return HoldCreation.Created(hold)
	}

	// 고유 제약 위반 뒤에 새 트랜잭션에서 부른다. 위반이 난 트랜잭션은 PostgreSQL이 더 이상 조회를 받지 않는다.
	@Transactional(readOnly = true)
	fun findExisting(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation {
		val existing = holds.findByUserIdAndRequestKey(userId, requestKey)
			?: error("고유 제약 위반 뒤인데 같은 요청 키의 선점이 없다: user=$userId")
		return matchExisting(existing, trainId, seats)
	}

	// 거절은 반환값으로 알리므로 정상 반환이 된다. 저장한 선점이 커밋되지 않게 롤백만 표시한다.
	// 이 트랜잭션이 가장 바깥이어야 예외 없이 롤백된다(HoldService.create의 주석).
	private fun rejectAndRollback(reason: HoldRejection): HoldCreation {
		TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
		return HoldCreation.Rejected(reason)
	}

	private companion object {
		// 명세 I2: 한도에 드는 것은 ACTIVE, PAYING, CONFIRMED 선점이다.
		val SEAT_OWNING_STATUSES = listOf(HoldStatus.ACTIVE, HoldStatus.PAYING, HoldStatus.CONFIRMED)
	}
}

// 명세 5절: 같은 사용자와 요청 키면 열차와 수량을 비교한다.
internal fun matchExisting(existing: Hold, trainId: Long, seats: Int): HoldCreation =
	if (existing.trainId == trainId && existing.seats == seats) HoldCreation.Existing(existing)
	else HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT)
