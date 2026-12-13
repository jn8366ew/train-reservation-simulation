package com.example.trainreservation.payment.gateway

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

// 명세 11절: 테스트가 정하는 두 설정이다(실험 4 문서 3절). 둘 다 메모리의 전역 값이고 바꿀 때까지 적용된다.
// 결과: 새 키를 어떻게 끝낼지. 처리 중(M10)이면 끝내지 않는다. 이미 있는 키에는 쓰지 않는다.
enum class FakeOutcome { APPROVE, DECLINE, PROCESSING }

// 장애: 키가 이미 있어도 모든 호출에 적용한다. 도달 못함(M9), 응답 유실(M8). M7은 주입하지 않는다(명세 14절).
enum class FakeFailure { NONE, UNREACHABLE, RESPONSE_LOST }

// 명세 11절: 설정값으로 두 구현 가운데 하나를 고른다. 기본값은 가짜 구현이다.
@Component
@ConditionalOnProperty(name = ["payment.gateway"], havingValue = "fake", matchIfMissing = true)
class FakePaymentGateway(private val jdbc: JdbcTemplate, transactionManager: PlatformTransactionManager) :
    PaymentGateway {

    // 명세 11절: 돌려줄 결과는 테스트가 정한다. 기본값은 승인이다.
    @Volatile
    var nextOutcome: FakeOutcome = FakeOutcome.APPROVE

    @Volatile
    var failure: FakeFailure = FakeFailure.NONE

    // 명세 11절: 호출자의 트랜잭션에 참여하지 않고 자기 트랜잭션으로 커밋한다.
    private val ownTransaction = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    override fun pay(attemptId: Long, idempotencyKey: String, amount: Long): PgResponse {
        // M9: 요청이 PG에 도달하지 못했다. DB를 건드리지 않는다.
        if (failure == FakeFailure.UNREACHABLE) return PgResponse.NoResponse
        val response = process(attemptId, idempotencyKey, amount)
        // M8: 평소대로 처리했지만 응답이 도착하지 않았다.
        return if (failure == FakeFailure.RESPONSE_LOST) PgResponse.NoResponse else response
    }

    private fun process(attemptId: Long, idempotencyKey: String, amount: Long): PgResponse {
        // 명세 11절 M3: 키를 먼저 넣어 커밋한다. 같은 키를 동시에 넣으면 하나만 들어가고 나머지는 기존 행으로 응답한다.
        // 조회 후 넣는 방식은 동시 요청에서 키 중복 오류가 났다(작업 2-4a 기록).
        val inserted = ownTransaction.execute {
            jdbc.update(
                """
				insert into mock_pg.payment (idempotency_key, attempt_id, amount, status)
				values (?, ?, ?, 'PROCESSING')
				on conflict (idempotency_key) do nothing
				""",
                idempotencyKey,
                attemptId,
                amount,
            )
        }
        if (inserted == 0) {
            val existing = find(idempotencyKey) ?: error("모의 PG 키 ${idempotencyKey}가 없다")
            return respondToExisting(existing, attemptId, amount)
        }
        return decideNew(idempotencyKey)
    }

    // 명세 11절 테스트용 확인 수단: 처리 중인 요청을 승인 또는 거절로 끝낸다. 가짜 구현에는 스스로 끝내는 주체가 없다.
    fun complete(idempotencyKey: String, approved: Boolean) {
        // 잘못 쓴 것을 조용히 넘기지 않는다.
        check(settle(idempotencyKey, approved) == 1) { "모의 PG 키 ${idempotencyKey}는 처리 중이 아니다" }
    }

    fun approvalCount(attemptId: Long): Int = jdbc.queryForObject(
        "select coalesce(sum(approval_count), 0) from mock_pg.payment where attempt_id = ?",
        Int::class.java,
        attemptId,
    )!!

    // 새 키의 결과를 정한다. 처리 중이면 둘째 트랜잭션을 실행하지 않는다(M10).
    private fun decideNew(idempotencyKey: String): PgResponse = when (nextOutcome) {
        FakeOutcome.APPROVE -> {
            settle(idempotencyKey, approved = true)
            PgResponse.Approved
        }

        FakeOutcome.DECLINE -> {
            settle(idempotencyKey, approved = false)
            PgResponse.Declined
        }

        FakeOutcome.PROCESSING -> PgResponse.Processing
    }

    // 둘째 트랜잭션: 처리 중인 행을 승인 또는 거절로 끝낸다. 갱신한 행 수를 돌려준다.
    private fun settle(idempotencyKey: String, approved: Boolean): Int = ownTransaction.execute {
        jdbc.update(
            """
				update mock_pg.payment
				set status = ?, approval_count = approval_count + ?
				where idempotency_key = ? and status = 'PROCESSING'
				""",
            if (approved) "APPROVED" else "DECLINED",
            if (approved) 1 else 0,
            idempotencyKey,
        )
    }!!

    // 명세 11절 M1, M2, M4, M5: 이미 있는 키에는 저장된 행으로만 응답한다. 결과를 새로 정하지 않는다.
    private fun respondToExisting(row: StoredPayment, attemptId: Long, amount: Long): PgResponse {
        if (row.attemptId != attemptId || row.amount != amount) return PgResponse.RequestError
        return when (row.status) {
            "PROCESSING" -> PgResponse.Processing
            "APPROVED" -> PgResponse.Approved
            "DECLINED" -> PgResponse.Declined
            else -> error("알 수 없는 모의 PG 상태: ${row.status}")
        }
    }

    private fun find(idempotencyKey: String): StoredPayment? = jdbc.query(
        "select attempt_id, amount, status from mock_pg.payment where idempotency_key = ?",
        { rs, _ -> StoredPayment(rs.getLong("attempt_id"), rs.getLong("amount"), rs.getString("status")) },
        idempotencyKey,
    ).firstOrNull()

    private class StoredPayment(val attemptId: Long, val amount: Long, val status: String)
}
