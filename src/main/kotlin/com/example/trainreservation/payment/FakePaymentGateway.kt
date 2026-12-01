package com.example.trainreservation.payment

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

// 테스트가 정상 응답 종류(승인, 거절)를 고르는 수단이다. 장애 주입(M7~M10)과는 별개다.
enum class FakeOutcome { APPROVE, DECLINE, PROCESSING }

// 작업 5-2 실패 확인용: 아직 pay가 읽지 않는다.
enum class FakeFailure { NONE, UNREACHABLE, RESPONSE_LOST }

@Component
class FakePaymentGateway(
	private val jdbc: JdbcTemplate,
	transactionManager: PlatformTransactionManager,
) : PaymentGateway {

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
		// 명세 11절 M3: 키를 먼저 넣어 커밋한다. 같은 키를 동시에 넣으면 하나만 들어가고 나머지는 기존 행으로 응답한다.
		// 조회 후 넣는 방식은 동시 요청에서 키 중복 오류가 났다(작업 2-4a 기록).
		val inserted = ownTransaction.execute {
			jdbc.update(
				"""
				insert into mock_pg.payment (idempotency_key, attempt_id, amount, status)
				values (?, ?, ?, 'PROCESSING')
				on conflict (idempotency_key) do nothing
				""",
				idempotencyKey, attemptId, amount,
			)
		}
		if (inserted == 0) {
			val existing = find(idempotencyKey) ?: error("모의 PG 키 ${idempotencyKey}가 없다")
			return respondToExisting(existing, attemptId, amount)
		}
		return complete(idempotencyKey)
	}

	fun complete(idempotencyKey: String, approved: Boolean): Unit = TODO("작업 5-2에서 구현")

	fun approvalCount(attemptId: Long): Int =
		jdbc.queryForObject(
			"select coalesce(sum(approval_count), 0) from mock_pg.payment where attempt_id = ?",
			Int::class.java, attemptId,
		)!!

	private fun complete(idempotencyKey: String): PgResponse {
		val approved = nextOutcome == FakeOutcome.APPROVE
		ownTransaction.executeWithoutResult {
			jdbc.update(
				"""
				update mock_pg.payment
				set status = ?, approval_count = approval_count + ?
				where idempotency_key = ? and status = 'PROCESSING'
				""",
				if (approved) "APPROVED" else "DECLINED", if (approved) 1 else 0, idempotencyKey,
			)
		}
		return if (approved) PgResponse.Approved else PgResponse.Declined
	}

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

	private fun find(idempotencyKey: String): StoredPayment? =
		jdbc.query(
			"select attempt_id, amount, status from mock_pg.payment where idempotency_key = ?",
			{ rs, _ -> StoredPayment(rs.getLong("attempt_id"), rs.getLong("amount"), rs.getString("status")) },
			idempotencyKey,
		).firstOrNull()

	private class StoredPayment(val attemptId: Long, val amount: Long, val status: String)
}
