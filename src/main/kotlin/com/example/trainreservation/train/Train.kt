package com.example.trainreservation.train

import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository

// 명세 1절 열차. 등급별 단가를 가진다(13절). 단가는 바뀌지 않는다.
// unitPrice는 일반석 단가다. 13-6 전부터 있던 unit_price 열을 이름을 바꾸지 않고 일반석에 쓴다(13단계 계획 4절).
@Entity
@Table(name = "train")
class Train(
	val totalSeats: Int,
	val unitPrice: Long,
	val firstClassUnitPrice: Long,
) {
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	var id: Long? = null
}

interface TrainRepository : JpaRepository<Train, Long>
