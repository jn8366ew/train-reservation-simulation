package com.example.trainreservation.train

import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query

@Entity
@Table(name = "train")
class Train(
	val totalSeats: Int,
	var availableSeats: Int,
	val unitPrice: Long,
) {
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	var id: Long? = null
}

interface TrainRepository : JpaRepository<Train, Long> {

	// 명세 8절: 선점 생성은 열차 재고 행의 락을 먼저 얻는다.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from Train t where t.id = :id")
	fun findByIdForUpdate(id: Long): Train?
}
