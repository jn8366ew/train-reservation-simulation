package com.example.trainreservation.train

import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table

// 명세 1절 좌석. 열차는 Hold처럼 id로 가리킨다. 호차와 번호를 나눠 두는 이유는 V3__seat.sql에 있다.
@Entity
@Table(name = "seat")
class Seat(
	val trainId: Long,
	val car: String,
	val no: Int,
	@Enumerated(EnumType.STRING)
	val grade: SeatGrade,
) {
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	var id: Long? = null
}

// 명세 1절 좌석 등급. 등급은 호차로 정해진다(I11).
enum class SeatGrade {
	STANDARD,
	FIRST,
}

// 명세 1절 등급별 단가. 열차마다 등급별로 하나씩이고 바뀌지 않는다.
// 선점 금액과 좌석 조회 가격이 이 함수로 등급의 단가를 고른다. 고르는 규칙을 한 곳에 둔다.
// standard는 train.unit_price, firstClass는 train.first_class_unit_price다.
class GradeUnitPrices(val standard: Long, val firstClass: Long) {
	fun of(grade: SeatGrade): Long = when (grade) {
		SeatGrade.STANDARD -> standard
		SeatGrade.FIRST -> firstClass
	}
}
