package com.example.trainreservation.train.repository

import com.example.trainreservation.train.domain.GradeUnitPrices
import com.example.trainreservation.train.domain.SeatGrade
import com.example.trainreservation.train.domain.SeatNumber
import com.example.trainreservation.train.dto.result.SeatResult
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository

// 잔여 수와 좌석 목록을 읽는다. 점유 여부는 선점 기능의 hold_seat를 읽기만 한다. 열차 행을 잠그지 않는다.
@Repository
class TrainSeatQueryRepository(private val jdbc: NamedParameterJdbcTemplate) {

    // 명세 8절 잔여 수: 총 좌석 수에서 그 열차의 활성 좌석 연결 수를 뺀다. null이면 열차가 없다.
    fun countAvailableSeats(trainId: Long): Int? = jdbc.query(
        """
			select t.total_seats - (select count(*) from hold_seat hs join seat s on s.id = hs.seat_id
			                        where s.train_id = t.id and hs.active) as available
			from train t where t.id = :trainId
        """.trimIndent(),
        mapOf("trainId" to trainId),
    ) { row, _ -> row.getInt("available") }.singleOrNull()

    // 명세 16절: 활성 좌석 연결이 있는 좌석이 UNAVAILABLE이다. 선점 상태와 점유자는 보지 않는다.
    // 좌석 목록과 점유 여부를 한 문장으로 읽어 한 스냅샷에서 나오게 한다.
    // 가격은 좌석 등급의 단가다(명세 1절 등급별 단가). 등급에서 단가를 고르는 규칙은 선점 금액과 같은 GradeUnitPrices를 쓴다.
    // 왼쪽 조인이라 열차가 있으면 행이 하나 이상이고, 좌석이 없으면 좌석 열이 null인 행 하나가 나온다.
    // 호차 → 번호의 숫자 오름차순이다. null이면 열차가 없다.
    fun findSeats(trainId: Long): List<SeatResult>? {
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
                SeatResult(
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
