package com.example.trainreservation.reservation.transaction

import com.example.trainreservation.reservation.domain.Reservation
import com.example.trainreservation.reservation.repository.ReservationRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

@Component
class ReservationCommandTransactions(private val reservations: ReservationRepository, private val clock: Clock) {

    // 명세 I6: 승인 반영에서 예약을 한 건 만든다. 결제 기능의 결과 반영 트랜잭션에 참여한다.
    // MANDATORY인 이유: 결제 시도 SUCCEEDED, 선점 CONFIRMED와 함께 커밋되거나 함께 롤백돼야 한다(명세 8절). 혼자 커밋하면 예약만 남을 수 있다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun createReservation(holdId: Long) {
        reservations.save(Reservation(holdId = holdId, createdAt = clock.instant()))
    }
}
