package com.example.trainreservation.train.domain

// 명세 16절 좌석 번호. 호차와 번호를 나눠 두는 이유는 V3__seat.sql과 같다. 문자열로 정렬하면 A10이 A2보다 앞에 온다.
data class SeatNumber(val car: Char, val no: Int) : Comparable<SeatNumber> {

    override fun compareTo(other: SeatNumber): Int = compareValuesBy(this, other, { it.car }, { it.no })

    override fun toString(): String = "$car$no"
}

// 명세 16절: 대문자 호차(A~T)와 앞자리 0 없는 번호(1~50)의 정규형만 받는다.
private val SEAT_NUMBER_PATTERN = Regex("^[A-T]([1-9]|[1-4][0-9]|50)$")

fun parseSeatNumber(value: String): SeatNumber? =
    if (SEAT_NUMBER_PATTERN.matches(value)) SeatNumber(value[0], value.substring(1).toInt()) else null
