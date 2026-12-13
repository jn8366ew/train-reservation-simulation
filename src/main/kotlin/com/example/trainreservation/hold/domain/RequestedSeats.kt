package com.example.trainreservation.hold.domain

import com.example.trainreservation.train.domain.SeatNumber
import com.example.trainreservation.train.domain.parseSeatNumber

// 명세 8절 판정 1(형식 검증). DB를 읽지 않는다. 빈 목록, 문자열이 아닌 원소(null), 정규형이 아닌 표기, 같은 좌석의 중복이면 null이다.
// 값을 고쳐서 받지 않는다(명세 16절). 표기 하나의 형식은 열차 기능의 parseSeatNumber가 판단한다.
fun parseSeatNumbers(raw: List<String?>): List<SeatNumber>? {
    if (raw.isEmpty()) return null
    val numbers = raw.map { value -> value?.let(::parseSeatNumber) ?: return null }
    return if (numbers.toSet().size == numbers.size) numbers else null
}
