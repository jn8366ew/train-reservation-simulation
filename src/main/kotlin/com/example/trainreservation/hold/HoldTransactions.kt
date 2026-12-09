package com.example.trainreservation.hold

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

// 선점 생성의 기존 선점 판정을 새 트랜잭션에서 하는 부분이다. HoldService가 트랜잭션 밖에서 부른다.
// 별도 빈으로 둔 이유: 같은 빈 안의 호출은 프록시를 거치지 않아 @Transactional이 적용되지 않는다.
@Component
class HoldTransactions(
	private val holds: HoldRepository,
	private val seatNumbers: HoldSeatNumbers,
) {

	// 고유 제약 위반 뒤에 새 트랜잭션에서 부른다. 위반이 난 트랜잭션은 PostgreSQL이 더 이상 조회를 받지 않는다.
	@Transactional(readOnly = true)
	fun findExisting(userId: String, trainId: Long, seats: List<SeatNumber>, requestKey: String): HoldCreation {
		val existing = holds.findByUserIdAndRequestKey(userId, requestKey)
			?: error("고유 제약 위반 뒤인데 같은 요청 키의 선점이 없다: user=$userId")
		// 선점과 그 좌석 연결은 한 트랜잭션으로 커밋되므로, 선점이 보이면 연결도 보인다.
		return matchExisting(existing, seatNumbers.of(existing.id!!), trainId, seats)
	}
}

// 명세 5절: 같은 사용자와 요청 키면 열차와 좌석 집합을 비교한다. 좌석의 순서는 무시한다.
// 취소·만료된 선점도 좌석 연결이 남아 있어(명세 I1 (다)) 같은 방식으로 비교한다.
internal fun matchExisting(existing: Hold, existingSeats: List<SeatNumber>, trainId: Long, seats: List<SeatNumber>): HoldCreation =
	if (existing.trainId == trainId && existingSeats.toSet() == seats.toSet()) HoldCreation.Existing(existing, existingSeats)
	else HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT)
