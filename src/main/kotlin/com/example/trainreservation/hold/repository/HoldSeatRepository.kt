package com.example.trainreservation.hold.repository

import com.example.trainreservation.train.domain.SeatNumber
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository

// 좌석 연결(hold_seat)을 넣고, 비활성화하고, 읽는다. 열차 행을 잠그거나 바꾸지 않는다.
// 호출자의 트랜잭션 경계를 그대로 쓰려고 @Transactional을 달지 않는다.
// JpaTransactionManager가 같은 연결을 NamedParameterJdbcTemplate에 넘기므로 JPA 쓰기와 함께 커밋·롤백된다.
@Repository
class HoldSeatRepository(private val jdbc: NamedParameterJdbcTemplate) {

    // 명세 8절 쓰기 트랜잭션 4: 이미 활성 연결이 있는 좌석은 건너뛴다. 들어간 행 수를 돌려준다.
    fun insertLinks(holdId: Long, seatIds: List<Long>): Int =
        jdbc.update(INSERT_LINKS, mapOf("holdId" to holdId, "seatIds" to seatIds))

    // 명세 8절: 선점 행을 먼저 잠그고(호출자) 그다음 그 선점의 좌석 연결을 바꾼다.
    // 다른 선점의 연결을 건드리지 않게 하는 것은 hold_id 조건이다. and active는 빈 갱신을 줄일 뿐이다.
    // 연결을 지우지 않는다(명세 I1 (다)). 이미 비활성이면 바뀌는 행이 없다(I7).
    fun release(holdId: Long) {
        jdbc.update(
            "update hold_seat set active = false where hold_id = :holdId and active",
            mapOf("holdId" to holdId),
        )
    }

    // 선점의 좌석 번호를 읽는다. 반환 뒤에도 연결은 남으므로(명세 I1 (다)) 활성·비활성 연결을 모두 읽는다.
    fun findSeatNumbers(holdId: Long): List<SeatNumber> = jdbc.query(
        "select s.car, s.no from hold_seat hs join seat s on s.id = hs.seat_id where hs.hold_id = :holdId",
        mapOf("holdId" to holdId),
    ) { row, _ -> SeatNumber(row.getString("car")[0], row.getInt("no")) }.sorted()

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
