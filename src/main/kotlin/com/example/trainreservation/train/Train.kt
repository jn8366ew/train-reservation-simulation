package com.example.trainreservation.train

import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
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

	// 명세 8절 조건부 UPDATE 방식: 잔여 수량이 요청 수량 이상일 때만 차감한다. 바뀐 행 수(0 또는 1)를 돌려준다.
	// READ COMMITTED에서 겹친 UPDATE는 앞 트랜잭션이 끝나기를 기다린 뒤 바뀐 행으로 조건을 다시 판단한다(ADR 0009).
	@Modifying
	@Query(
		value = "update train set available_seats = available_seats - :seats where id = :id and available_seats >= :seats",
		nativeQuery = true,
	)
	fun decrementIfAvailable(id: Long, seats: Int): Int
}
