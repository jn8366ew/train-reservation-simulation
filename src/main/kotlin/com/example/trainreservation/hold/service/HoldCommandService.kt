package com.example.trainreservation.hold.service

import com.example.trainreservation.hold.domain.parseSeatNumbers
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCancellation
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldRejection
import com.example.trainreservation.hold.dto.result.HoldResult
import com.example.trainreservation.hold.transaction.HoldCommandTransactions
import com.example.trainreservation.hold.transaction.HoldQueryTransactions
import com.example.trainreservation.train.domain.SeatNumber
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import java.time.Clock

@Service
class HoldCommandService(
    private val queries: HoldQueryTransactions,
    private val commands: HoldCommandTransactions,
    private val clock: Clock,
) {

    // 명세 8절 선점 생성(ADR 0013). 트랜잭션을 걸지 않는 조정 메서드다. 이유는 셋이다.
    // 1. 읽기 단계와 쓰기 트랜잭션은 별도 빈의 메서드다. 읽기가 끝나 연결을 돌려준 뒤에 쓰기를 부른다. 요청 하나가 두 연결을 겹쳐 쥐지 않는다.
    // 2. 같은 요청 키의 동시 요청은 저장에서 고유 제약 위반이 된다. PostgreSQL은 위반이 난 트랜잭션에서 더 이상 조회를 받지 않으므로
    //    다시 조회는 그 트랜잭션이 끝난 뒤 새 트랜잭션에서 해야 한다.
    // 3. 검사에서 거절할 때 쓰기 트랜잭션은 롤백만 표시하고 정상 반환한다. 바깥에 트랜잭션이 또 있으면
    //    바깥이 커밋할 때 UnexpectedRollbackException이 난다.
    fun createHold(command: CreateHoldCommand): HoldCreation {
        val (userId, trainId, seats, requestKey) = command
        // 판정 1: 형식 검증은 읽기 단계보다 먼저 한다. 고유 제약 위반 뒤의 비교도 검증된 좌석 집합을 써야 해서 여기서 한다.
        val numbers = parseSeatNumbers(seats) ?: return HoldCreation.Rejected(HoldRejection.INVALID_SEATS)
        return try {
            createNew(userId, trainId, numbers, requestKey)
        } catch (e: DataIntegrityViolationException) {
            if (!isRequestKeyViolation(e)) throw e
            matchExisting(queries.findByRequestKey(userId, requestKey), trainId, numbers)
        }
    }

    fun cancelHold(userId: String, holdId: Long): HoldCancellation = commands.cancelHold(userId, holdId)

    // 만료 처리한 선점 수를 돌려준다. 선점마다 별도 트랜잭션이다. 한 건이 경합에서 져도 나머지는 반영된다.
    fun expireHolds(): Int = queries.findExpiredHoldIds(clock.instant()).count { commands.expireHold(it) }

    private fun createNew(userId: String, trainId: Long, seats: List<SeatNumber>, requestKey: String): HoldCreation {
        val snapshot = queries.readForCreation(userId, trainId, requestKey, seats)
        // 판정 2: 기존 선점 판정을 열차·좌석 존재와 한도·점유보다 먼저 한다.
        snapshot.existing?.let { return matchExisting(it, trainId, seats) }
        // 판정 3: 쓰기 트랜잭션은 열차 없음을 판정하지 않는다. 없는 열차로 저장하면 외래 키 오류가 난다.
        val unitPrices = snapshot.unitPrices ?: return HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND)
        // 판정 4: 형식 검증에서 중복을 걸렀으므로 찾은 행 수만 비교하면 된다.
        if (snapshot.seats.size != seats.size) return HoldCreation.Rejected(HoldRejection.INVALID_SEATS)
        // 판정 5, 6은 쓰기 트랜잭션에서만 한다. 금액은 새 선점을 저장하는 경로에서만 계산한다.
        // 금액은 요청한 좌석의 등급별 단가 합이다(명세 8절 쓰기 2번). 판정 4를 통과했으므로 snapshot.seats가 요청한 좌석 전부다.
        // 단가는 바뀌지 않아 락 없이 읽은 값을 쓴다(명세 2절).
        val amount = snapshot.seats.sumOf { unitPrices.of(it.grade) }
        return commands.createHold(userId, trainId, seats, snapshot.seats.map { it.id }, requestKey, amount = amount)
    }
}

// 명세 5절: 같은 사용자와 요청 키면 열차와 좌석 집합을 비교한다. 좌석의 순서는 무시한다.
// 취소·만료된 선점도 좌석 연결이 남아 있어(명세 I1 (다)) 같은 방식으로 비교한다.
private fun matchExisting(existing: HoldResult, trainId: Long, seats: List<SeatNumber>): HoldCreation =
    if (existing.trainId == trainId && existing.seats.toSet() == seats.toSet()) {
        HoldCreation.Existing(existing)
    } else {
        HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT)
    }

// V1 마이그레이션의 unique (user_id, request_key)에 PostgreSQL이 붙인 이름이다.
private const val REQUEST_KEY_CONSTRAINT = "hold_user_id_request_key_key"

// 다른 제약 위반(재고 check 등)은 같은 요청 키의 문제가 아니므로 그대로 던진다.
private fun isRequestKeyViolation(e: DataIntegrityViolationException): Boolean =
    generateSequence<Throwable>(e) { it.cause }
        .filterIsInstance<ConstraintViolationException>()
        .any { it.constraintName == REQUEST_KEY_CONSTRAINT }
