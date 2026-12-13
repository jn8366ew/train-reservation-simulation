package com.example.trainreservation.hold.transaction

import com.example.trainreservation.config.HoldProperties
import com.example.trainreservation.hold.domain.Hold
import com.example.trainreservation.hold.domain.HoldEvent
import com.example.trainreservation.hold.domain.HoldSnapshot
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.domain.HoldTransitionDecision
import com.example.trainreservation.hold.domain.HoldTransitionPolicy
import com.example.trainreservation.hold.domain.SEAT_OWNING_STATUSES
import com.example.trainreservation.hold.domain.StockEffect
import com.example.trainreservation.hold.dto.result.CancelRejection
import com.example.trainreservation.hold.dto.result.HoldCancellation
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldPaymentState
import com.example.trainreservation.hold.dto.result.HoldRejection
import com.example.trainreservation.hold.dto.result.toResult
import com.example.trainreservation.hold.repository.HoldRepository
import com.example.trainreservation.hold.repository.HoldSeatRepository
import com.example.trainreservation.train.domain.SeatNumber
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionAspectSupport
import java.time.Clock
import java.time.temporal.ChronoUnit

@Component
class HoldCommandTransactions(
    private val holds: HoldRepository,
    private val holdSeats: HoldSeatRepository,
    private val clock: Clock,
    private val properties: HoldProperties,
) {

    // 명세 8절 쓰기 트랜잭션: 권고 락 → 저장 → 합계 → 좌석 연결 삽입. 열차 없음과 좌석 존재는 읽기 단계의 판정에 기댄다.
    // 열차 행을 잠그거나 바꾸지 않는다.
    @Transactional
    fun createHold(
        userId: String,
        trainId: Long,
        seats: List<SeatNumber>,
        seatIds: List<Long>,
        requestKey: String,
        amount: Long,
    ): HoldCreation {
        // 명세 8절: 같은 사용자·열차의 합계를 보호 아래에서 읽으려고 권고 락을 먼저 얻는다.
        // 합계와 다른 문장으로 둔다. 한 문장이면 합계의 스냅샷이 락을 얻기 전에 잡힐 수 있다(ADR 0009).
        // 키가 겹치는 다른 사용자·열차는 서로 기다릴 뿐이고 결과는 바뀌지 않는다.
        holds.lockUserTrain(userId.hashCode(), trainId.toInt())

        // 만료 시각은 생성 때 한 번 정한다(ADR 0002 결정 2). DB가 보존하는 해상도(1µs)로 잘라 확정해,
        // 저장한 값과 첫 응답이 같고 재전송·단건 조회도 같은 값을 주게 한다.
        val expiresAt = clock.instant().plus(properties.holdDuration).truncatedTo(ChronoUnit.MICROS)

        // 명세 8절: 저장을 검사보다 먼저 한다. 같은 요청 키의 동시 요청이 고유 제약에서 판정되게 한다.
        // IDENTITY라 즉시 INSERT된다. 그래서 아래 좌석 연결의 외래 키가 이 선점을 가리킬 수 있다.
        val hold = holds.save(
            Hold(
                trainId = trainId,
                userId = userId,
                // 결정 17: DB에는 좌석 수를 둔다. 한도 합계(I2)가 이 값으로 센다.
                seats = seats.size,
                // 명세 8절 쓰기 트랜잭션 2: 금액은 저장할 때 기록한다. 확보 뒤에 다시 써넣지 않는다.
                amount = amount,
                status = HoldStatus.ACTIVE,
                expiresAt = expiresAt,
                requestKey = requestKey,
            ),
        )

        // 방금 저장한 선점이 합계에 들어 있으므로 요청 좌석 수를 더하지 않는다.
        val owned = holds.sumSeats(userId, trainId, SEAT_OWNING_STATUSES)
        if (owned > properties.userSeatLimit) return rejectAndRollback(HoldRejection.USER_LIMIT_EXCEEDED)

        // 명세 8절 쓰기 트랜잭션 4: 들어간 행 수가 모자라면 점유다.
        val inserted = holdSeats.insertLinks(hold.id!!, seatIds)
        if (inserted != seatIds.size) return rejectAndRollback(HoldRejection.SEAT_TAKEN)

        return HoldCreation.Created(hold.toResult(seats))
    }

    @Transactional
    fun cancelHold(userId: String, holdId: Long): HoldCancellation {
        val hold = holds.findByIdForUpdate(holdId)
            ?: return HoldCancellation.Rejected(CancelRejection.HOLD_NOT_FOUND)
        // 명세 4절: 소유자가 아닌 사용자의 취소는 거절한다. 전이 정책에는 소유자가 없어 여기서 막는다.
        if (hold.userId != userId) return HoldCancellation.Rejected(CancelRejection.NOT_OWNER)

        return when (val decision = decideNow(hold, HoldEvent.Cancel)) {
            is HoldTransitionDecision.Transition -> {
                applyTransition(hold, decision.holdStatus, decision.stockEffect)
                HoldCancellation.Cancelled(hold.toResult(holdSeats.findSeatNumbers(holdId)))
            }

            HoldTransitionDecision.NoChange -> HoldCancellation.Unchanged(
                hold.toResult(holdSeats.findSeatNumbers(holdId)),
            )

            is HoldTransitionDecision.Rejected -> HoldCancellation.Rejected(CancelRejection.NOT_CANCELLABLE)
        }
    }

    // 만료 작업이 선점마다 부른다. 선점 하나가 한 트랜잭션이다(명세 8절 H3 묶음).
    @Transactional
    fun expireHold(holdId: Long): Boolean {
        val hold = holds.findByIdForUpdate(holdId) ?: return false
        return when (val decision = decideNow(hold, HoldEvent.Expire)) {
            is HoldTransitionDecision.Transition -> {
                applyTransition(hold, decision.holdStatus, decision.stockEffect)
                true
            }

            HoldTransitionDecision.NoChange, is HoldTransitionDecision.Rejected -> false
        }
    }

    // 결제 기능의 트랜잭션에 참여해 선점 행을 잠근다(명세 8절: 선점 행을 먼저 잠근다).
    // MANDATORY인 이유: 혼자 커밋하면 잠금이 바로 풀려, 결제의 판정과 반영이 잠금의 보호 밖에 놓인다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun lockForPayment(holdId: Long): HoldPaymentState? = holds.findByIdForUpdate(holdId)?.let {
        HoldPaymentState(it.id!!, it.userId, it.status, it.expiresAt, it.currentAttemptId, it.amount)
    }

    // 결제 기능이 결제 전이 정책으로 정한 선점 쪽 변경을 반영한다. lockForPayment로 잠근 같은 트랜잭션에서 부른다.
    // MANDATORY인 이유: 결제 시도·선점·예약의 변경이 한 트랜잭션으로 커밋돼야 한다(명세 8절). 혼자 커밋하면 일부만 남을 수 있다.
    // currentAttemptId가 있으면 새 결제 시도를 현재 시도로 기록한다(결제 시작).
    @Transactional(propagation = Propagation.MANDATORY)
    fun applyPaymentTransition(
        holdId: Long,
        holdStatus: HoldStatus,
        stockEffect: StockEffect,
        currentAttemptId: Long?,
    ) {
        // 같은 트랜잭션에서 잠가 영속성 컨텍스트에 있는 엔티티다. 다시 조회하는 SQL이 나가지 않는다.
        val hold = holds.findById(holdId).orElseThrow()
        currentAttemptId?.let { hold.currentAttemptId = it }
        applyTransition(hold, holdStatus, stockEffect)
    }

    // 선점 행을 잠근 뒤에 부른다. 반환이 필요한 전이에서 그 선점의 좌석 연결을 비활성화한다.
    private fun applyTransition(hold: Hold, holdStatus: HoldStatus, stockEffect: StockEffect) {
        hold.status = holdStatus
        when (stockEffect) {
            StockEffect.RELEASE -> holdSeats.release(hold.id!!)

            // 확정은 좌석 연결을 그대로 둔다. 확정 수량은 CONFIRMED 선점의 합이라 따로 적지 않는다(명세 I1).
            StockEffect.NONE, StockEffect.CONFIRM -> Unit
        }
    }

    // 명세 7절: 판정 시각은 선점 행을 잠가 상태를 읽은 뒤에 읽는다.
    private fun decideNow(hold: Hold, event: HoldEvent): HoldTransitionDecision =
        HoldTransitionPolicy.decide(HoldSnapshot(hold.status, hold.expiresAt), event, clock.instant())

    // 거절은 반환값으로 알리므로 정상 반환이 된다. 저장한 선점과 이미 넣은 좌석 연결이 커밋되지 않게 롤백만 표시한다.
    // 이 트랜잭션이 가장 바깥이어야 예외 없이 롤백된다(HoldCommandService.createHold의 주석).
    private fun rejectAndRollback(reason: HoldRejection): HoldCreation {
        TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
        return HoldCreation.Rejected(reason)
    }
}
