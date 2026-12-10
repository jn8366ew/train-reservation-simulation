package com.example.trainreservation.hold

import com.example.trainreservation.train.GradeUnitPrices
import com.example.trainreservation.train.SeatGrade
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Component

// 좌석 조회의 한 줄. available은 활성 좌석 연결이 없다는 뜻이다(명세 16절). 점유자와 결제 진행 상태는 담지 않는다.
data class SeatView(val number: SeatNumber, val grade: SeatGrade, val price: Long, val available: Boolean)

// 좌석 반환, 잔여 수 조회, 좌석 조회를 담당한다.
interface SeatStock {

	// 반환 전이에서 TransitionWriter가 호출자의 트랜잭션 안에서, 선점 행을 잠근 뒤에 부른다.
	fun release(hold: Hold)

	// 잔여 좌석 조회. null이면 열차가 없다.
	fun available(trainId: Long): Int?

	// 좌석 조회. 호차 → 번호의 숫자 오름차순이다. null이면 열차가 없다.
	fun seats(trainId: Long): List<SeatView>?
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

	// 명세 8절 잔여 수: 총 좌석 수에서 그 열차의 활성 좌석 연결 수를 뺀다.
	override fun available(trainId: Long): Int? =
		jdbc.query(
			"""
			select t.total_seats - (select count(*) from hold_seat hs join seat s on s.id = hs.seat_id
			                        where s.train_id = t.id and hs.active) as available
			from train t where t.id = :trainId
			""".trimIndent(),
			mapOf("trainId" to trainId),
		) { row, _ -> row.getInt("available") }.singleOrNull()

	// 명세 16절: 활성 좌석 연결이 있는 좌석이 UNAVAILABLE이다. 선점 상태와 점유자는 보지 않는다.
	// 좌석 목록과 점유 여부를 한 문장으로 읽어 한 스냅샷에서 나오게 한다. 열차 행을 잠그지 않는다.
	// 가격은 좌석 등급의 단가다(명세 1절 등급별 단가). 등급에서 단가를 고르는 규칙은 선점 금액과 같은 GradeUnitPrices를 쓴다.
	// 왼쪽 조인이라 열차가 있으면 행이 하나 이상이고, 좌석이 없으면 좌석 열이 null인 행 하나가 나온다.
	override fun seats(trainId: Long): List<SeatView>? {
		val rows = jdbc.query(
			"""
			select s.car, s.no, s.grade, t.unit_price, t.first_class_unit_price,
			       exists(select 1 from hold_seat hs where hs.seat_id = s.id and hs.active) as taken
			from train t
			left join seat s on s.train_id = t.id
			where t.id = :trainId
			order by s.car, s.no
			""".trimIndent(),
			mapOf("trainId" to trainId),
		) { row, _ ->
			row.getString("car")?.let { car ->
				val grade = SeatGrade.valueOf(row.getString("grade"))
				SeatView(
					SeatNumber(car[0], row.getInt("no")),
					grade,
					GradeUnitPrices(row.getLong("unit_price"), row.getLong("first_class_unit_price")).of(grade),
					!row.getBoolean("taken"),
				)
			}
		}
		if (rows.isEmpty()) return null
		return rows.filterNotNull()
	}
}
