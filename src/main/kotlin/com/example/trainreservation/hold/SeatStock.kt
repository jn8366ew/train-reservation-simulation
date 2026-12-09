package com.example.trainreservation.hold

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Component

// 좌석 반환과 잔여 수 조회를 담당한다.
interface SeatStock {

	// 반환 전이에서 TransitionWriter가 호출자의 트랜잭션 안에서, 선점 행을 잠근 뒤에 부른다.
	fun release(hold: Hold)

	// 잔여 좌석 조회. null이면 열차가 없다.
	fun available(trainId: Long): Int?
}

// 좌석 연결로 반환과 잔여 수를 계산하는 구현이다. 열차 행을 잠그거나 바꾸지 않는다.
// 호출자의 트랜잭션 경계를 그대로 쓰려고 @Transactional을 달지 않는다.
@Component
class HoldSeatStock(
	private val jdbc: NamedParameterJdbcTemplate,
) : SeatStock {

	// 명세 8절: 선점 행을 먼저 잠그고(호출자) 그다음 그 선점의 좌석 연결을 바꾼다.
	// 다른 선점의 연결을 건드리지 않게 하는 것은 hold_id 조건이다. and active는 빈 갱신을 줄일 뿐이다.
	// 연결을 지우지 않는다(명세 I1 (다)). 이미 비활성이면 바뀌는 행이 없다(I7).
	override fun release(hold: Hold) {
		jdbc.update("update hold_seat set active = false where hold_id = :holdId and active", mapOf("holdId" to hold.id!!))
	}

	// 명세 8절 잔여 수: 총 좌석 수에서 그 열차의 활성 좌석 연결 수를 뺀다. 열차 행의 available_seats는 읽지 않는다.
	override fun available(trainId: Long): Int? =
		jdbc.query(
			"""
			select t.total_seats - (select count(*) from hold_seat hs join seat s on s.id = hs.seat_id
			                        where s.train_id = t.id and hs.active) as available
			from train t where t.id = :trainId
			""".trimIndent(),
			mapOf("trainId" to trainId),
		) { row, _ -> row.getInt("available") }.singleOrNull()
}
