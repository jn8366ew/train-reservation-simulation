package com.example.trainreservation.hold.transaction

import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.result.HoldCreationSnapshot
import com.example.trainreservation.hold.dto.result.HoldLookup
import com.example.trainreservation.hold.dto.result.HoldResult
import com.example.trainreservation.hold.dto.result.LookupRejection
import com.example.trainreservation.hold.dto.result.toResult
import com.example.trainreservation.hold.repository.HoldCreationQueryRepository
import com.example.trainreservation.hold.repository.HoldRepository
import com.example.trainreservation.hold.repository.HoldSeatRepository
import com.example.trainreservation.train.domain.SeatNumber
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Component
class HoldQueryTransactions(
    private val holds: HoldRepository,
    private val holdSeats: HoldSeatRepository,
    private val creationQueries: HoldCreationQueryRepository,
) {

    // 명세 8절 선점 생성의 읽기 단계: 행 잠금과 권고 락을 요청하지 않는 읽기 전용 트랜잭션이고, 데이터를 변경하지 않는다.
    // 두 문장은 다른 스냅샷이다. 읽기 단계는 한도와 점유를 판정하지 않으므로 나눠 읽어도 재전송이 그것으로 거절되지 않는다.
    // 문장 2는 열차가 있고 기존 선점이 없을 때만 읽는다.
    @Transactional(readOnly = true)
    fun readForCreation(
        userId: String,
        trainId: Long,
        requestKey: String,
        seats: List<SeatNumber>,
    ): HoldCreationSnapshot {
        val first = creationQueries.findExistingAndTrain(userId, trainId, requestKey)
        if (first.existing != null || first.unitPrices == null) return first
        return HoldCreationSnapshot(
            existing = null,
            unitPrices = first.unitPrices,
            seats = creationQueries.findSeats(trainId, seats),
        )
    }

    // 요청 키 고유 제약 위반 뒤에 새 트랜잭션에서 부른다. 위반이 난 트랜잭션은 PostgreSQL이 더 이상 조회를 받지 않는다.
    @Transactional(readOnly = true)
    fun findByRequestKey(userId: String, requestKey: String): HoldResult {
        val existing = holds.findByUserIdAndRequestKey(userId, requestKey)
            ?: error("고유 제약 위반 뒤인데 같은 요청 키의 선점이 없다: user=$userId")
        // 선점과 그 좌석 연결은 한 트랜잭션으로 커밋되므로, 선점이 보이면 연결도 보인다.
        return existing.toResult(holdSeats.findSeatNumbers(existing.id!!))
    }

    // 명세 2절 선점 단건 조회. 상태를 바꾸지 않으므로 선점 행을 잠그지 않는다.
    // 선점과 좌석 번호를 한 읽기 트랜잭션에서 읽는다. 좌석 연결은 활성 여부만 바뀌고 지워지지 않아 두 문장 사이에 취소가 커밋돼도 좌석은 같다.
    @Transactional(readOnly = true)
    fun getHold(userId: String, holdId: Long): HoldLookup {
        val hold = holds.findById(holdId).orElse(null)
            ?: return HoldLookup.Rejected(LookupRejection.HOLD_NOT_FOUND)
        // 명세 4절: 소유자가 아닌 사용자의 단건 조회는 거절한다. 남의 선점의 좌석은 읽지 않는다.
        if (hold.userId != userId) return HoldLookup.Rejected(LookupRejection.NOT_OWNER)
        return HoldLookup.Found(hold.toResult(holdSeats.findSeatNumbers(holdId)))
    }

    // 만료 후보만 고른다. 실제 판정은 선점마다 락을 얻은 뒤 다시 한다.
    @Transactional(readOnly = true)
    fun findExpiredHoldIds(now: Instant): List<Long> = holds.findIdsExpiredAt(HoldStatus.ACTIVE, now)
}
