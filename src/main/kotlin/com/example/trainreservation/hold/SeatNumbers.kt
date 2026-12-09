package com.example.trainreservation.hold

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Component

// 명세 16절 좌석 번호. 호차와 번호를 나눠 두는 이유는 V3__seat.sql과 같다. 문자열로 정렬하면 A10이 A2보다 앞에 온다.
data class SeatNumber(val car: Char, val no: Int) : Comparable<SeatNumber> {

	override fun compareTo(other: SeatNumber): Int = compareValuesBy(this, other, { it.car }, { it.no })

	override fun toString(): String = "$car$no"
}

// 명세 16절: 대문자 호차(A~T)와 앞자리 0 없는 번호(1~50)의 정규형만 받는다.
private val SEAT_NUMBER_PATTERN = Regex("^[A-T]([1-9]|[1-4][0-9]|50)$")

fun parseSeatNumber(value: String): SeatNumber? =
	if (SEAT_NUMBER_PATTERN.matches(value)) SeatNumber(value[0], value.substring(1).toInt()) else null

// 명세 8절 판정 1(형식 검증). DB를 읽지 않는다. 빈 목록, 문자열이 아닌 원소(null), 정규형이 아닌 표기, 같은 좌석의 중복이면 null이다.
// 값을 고쳐서 받지 않는다(명세 16절).
fun parseSeatNumbers(raw: List<String?>): List<SeatNumber>? {
	if (raw.isEmpty()) return null
	val numbers = raw.map { value -> value?.let(::parseSeatNumber) ?: return null }
	return if (numbers.toSet().size == numbers.size) numbers else null
}

// 선점의 좌석 번호를 읽는다. 반환 뒤에도 연결은 남으므로(명세 I1 (다)) 활성·비활성 연결을 모두 읽는다.
// 호출자의 트랜잭션 경계를 그대로 쓰려고 @Transactional을 달지 않는다.
@Component
class HoldSeatNumbers(
	private val jdbc: NamedParameterJdbcTemplate,
) {

	fun of(holdId: Long): List<SeatNumber> =
		jdbc.query(
			"select s.car, s.no from hold_seat hs join seat s on s.id = hs.seat_id where hs.hold_id = :holdId",
			mapOf("holdId" to holdId),
		) { row, _ -> SeatNumber(row.getString("car")[0], row.getInt("no")) }.sorted()
}
