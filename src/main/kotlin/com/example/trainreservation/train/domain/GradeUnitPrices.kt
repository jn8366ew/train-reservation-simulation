package com.example.trainreservation.train.domain

// 명세 1절 등급별 단가. 열차마다 등급별로 하나씩이고 바뀌지 않는다.
// 선점 금액과 좌석 조회 가격이 이 함수로 등급의 단가를 고른다. 고르는 규칙을 한 곳에 둔다.
// standard는 train.unit_price, firstClass는 train.first_class_unit_price다.
class GradeUnitPrices(val standard: Long, val firstClass: Long) {
    fun of(grade: SeatGrade): Long = when (grade) {
        SeatGrade.STANDARD -> standard
        SeatGrade.FIRST -> firstClass
    }
}
