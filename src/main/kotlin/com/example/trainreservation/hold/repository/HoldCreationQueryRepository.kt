package com.example.trainreservation.hold.repository

import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.result.HoldCreationSnapshot
import com.example.trainreservation.hold.dto.result.HoldResult
import com.example.trainreservation.hold.dto.result.SeatRow
import com.example.trainreservation.train.domain.GradeUnitPrices
import com.example.trainreservation.train.domain.SeatGrade
import com.example.trainreservation.train.domain.SeatNumber
import com.example.trainreservation.train.domain.parseSeatNumber
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.OffsetDateTime

// 명세 8절 선점 생성의 읽기 단계 두 문장. 열차와 좌석 테이블은 읽기만 한다.
@Repository
class HoldCreationQueryRepository(private val jdbc: NamedParameterJdbcTemplate) {

    // 문장 1. 열차가 없으면 unitPrices가 null이고, 좌석은 읽지 않아 비어 있다.
    fun findExistingAndTrain(userId: String, trainId: Long, requestKey: String): HoldCreationSnapshot =
        jdbc.queryForObject(
            EXISTING_AND_TRAIN,
            mapOf("userId" to userId, "trainId" to trainId, "requestKey" to requestKey),
        ) { row, _ -> HoldCreationSnapshot(existingHold(row), unitPrices(row), emptyList()) }!!

    // 문장 2. 요청한 좌석 가운데 그 열차에 있는 것의 id와 등급.
    fun findSeats(trainId: Long, seats: List<SeatNumber>): List<SeatRow> = jdbc.query(
        SEATS,
        mapOf("trainId" to trainId, "numbers" to seats.map { it.toString() }),
    ) { row, _ -> SeatRow(row.getLong("id"), SeatGrade.valueOf(row.getString("grade"))) }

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

        // 문장 2. 좌석 번호 목록은 NamedParameterJdbcTemplate이 자리표시자로 펼친다.
        val SEATS = """
			select id, grade from seat
			where train_id = :trainId and car || no in (:numbers)
        """.trimIndent()
    }
}

private fun ResultSet.getNullableLong(column: String): Long? = getObject(column, java.lang.Long::class.java)?.toLong()

// 문장 1의 열차 단가 두 열. 열차가 없으면 왼쪽 조인이라 둘 다 null이다. 두 열 모두 not null이라 하나만 null인 경우는 없다.
private fun unitPrices(row: ResultSet): GradeUnitPrices? = row.getNullableLong("unit_price")?.let { standard ->
    GradeUnitPrices(standard, row.getLong("first_class_unit_price"))
}

// 문장 1의 hold_ 열로 기존 선점과 그 좌석 번호를 만든다. hold_seats와 hold_current_attempt_id는 결과에 쓰지 않는다.
private fun existingHold(row: ResultSet): HoldResult? = row.getNullableLong("hold_id")?.let { holdId ->
    @Suppress("UNCHECKED_CAST")
    val numbers = (row.getArray("hold_seat_numbers").array as Array<String>)
        .map { checkNotNull(parseSeatNumber(it)) { "저장된 좌석 번호가 정규형이 아니다: $it" } }
        .sorted()
    HoldResult(
        id = holdId,
        trainId = row.getLong("hold_train_id"),
        seats = numbers,
        amount = row.getLong("hold_amount"),
        status = HoldStatus.valueOf(row.getString("hold_status")),
        expiresAt = row.getObject("hold_expires_at", OffsetDateTime::class.java).toInstant(),
    )
}
