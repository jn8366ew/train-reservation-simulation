package com.example.trainreservation.hold

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

// 선점 생성의 기존 선점 판정을 새 트랜잭션에서 하는 부분이다. HoldService가 트랜잭션 밖에서 부른다.
// 별도 빈으로 둔 이유: 같은 빈 안의 호출은 프록시를 거치지 않아 @Transactional이 적용되지 않는다.
@Component
class HoldTransactions(
	private val holds: HoldRepository,
) {

	// 고유 제약 위반 뒤에 새 트랜잭션에서 부른다. 위반이 난 트랜잭션은 PostgreSQL이 더 이상 조회를 받지 않는다.
	@Transactional(readOnly = true)
	fun findExisting(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation {
		val existing = holds.findByUserIdAndRequestKey(userId, requestKey)
			?: error("고유 제약 위반 뒤인데 같은 요청 키의 선점이 없다: user=$userId")
		return matchExisting(existing, trainId, seats)
	}
}

// 명세 5절: 같은 사용자와 요청 키면 열차와 수량을 비교한다.
internal fun matchExisting(existing: Hold, trainId: Long, seats: Int): HoldCreation =
	if (existing.trainId == trainId && existing.seats == seats) HoldCreation.Existing(existing)
	else HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT)
