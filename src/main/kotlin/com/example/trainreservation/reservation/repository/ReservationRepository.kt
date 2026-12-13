package com.example.trainreservation.reservation.repository

import com.example.trainreservation.reservation.domain.Reservation
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface ReservationRepository : JpaRepository<Reservation, Long> {
    fun findByHoldId(holdId: Long): Reservation?

    // 명세 4절: 내 예약 조회는 다른 사용자의 예약을 돌려주지 않는다. 선점의 사용자로 고른다(선점 테이블은 읽기만 한다).
    @Query("select r from Reservation r join Hold h on h.id = r.holdId where h.userId = :userId order by r.id")
    fun findByUserId(userId: String): List<Reservation>
}
