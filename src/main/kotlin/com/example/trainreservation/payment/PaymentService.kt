package com.example.trainreservation.payment

import com.example.trainreservation.hold.PaymentAttemptStatus
import com.example.trainreservation.hold.PaymentResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

// 명세 9절 첫 단계(저장)의 결과
sealed interface PaymentBegin {
	data class Started(val holdId: Long, val attemptId: Long, val pgIdempotencyKey: String, val amount: Long) : PaymentBegin

	// 명세 5절: 같은 (선점, 요청 키)의 재전송에는 기존 결제 시도의 현재 상태를 돌려준다.
	data class Existing(val outcome: PaymentOutcome) : PaymentBegin

	data class Rejected(val reason: PaymentRejection) : PaymentBegin
}

enum class PaymentRejection { HOLD_NOT_FOUND, NOT_OWNER, NOT_PAYABLE }

// 명세 2절 결제 시작의 응답: 확정, 실패, 확인 중
sealed interface PaymentOutcome {
	data object Confirmed : PaymentOutcome

	data object Failed : PaymentOutcome

	// 명세 16절: 응답은 시도의 현재 상태를 담는다. PENDING과 UNKNOWN을 구분해 남긴다.
	data class Checking(val status: PaymentAttemptStatus) : PaymentOutcome

	data class Rejected(val reason: PaymentRejection) : PaymentOutcome
}

// 트랜잭션을 걸지 않는다. 명세 9절: PG 호출은 DB 트랜잭션 밖에서 한다.
// 세 단계를 따로 부를 수 있게 둔다. 단계 사이의 상황(만료 경합, 장애 지점)을 테스트가 재현한다.
@Service
class PaymentService(
	private val transactions: PaymentTransactions,
	private val gateway: PaymentGateway,
) {

	fun start(userId: String, holdId: Long, requestKey: String): PaymentOutcome =
		when (val begun = begin(userId, holdId, requestKey)) {
			is PaymentBegin.Started -> applyResult(begun, requestPg(begun))
			is PaymentBegin.Existing -> begun.outcome
			is PaymentBegin.Rejected -> PaymentOutcome.Rejected(begun.reason)
		}

	// 1단계: 저장
	fun begin(userId: String, holdId: Long, requestKey: String): PaymentBegin =
		transactions.begin(userId, holdId, requestKey)

	// 2단계: PG 호출. 1단계가 돌려준 값만 써서 DB를 읽지 않는다.
	fun requestPg(started: PaymentBegin.Started): PgResponse =
		gateway.pay(started.attemptId, started.pgIdempotencyKey, started.amount)

	// 3단계: 결과 반영
	fun applyResult(started: PaymentBegin.Started, response: PgResponse): PaymentOutcome =
		transactions.applyResult(started.holdId, started.attemptId, resultOf(response, started.attemptId))
}

private val log = LoggerFactory.getLogger(PaymentService::class.java)

// 명세 1절 결과 불명, 11절 요청 오류의 처리: 승인과 거절 말고는 모두 결과 불명으로 다룬다.
// 결제 시작과 복구 작업이 같은 변환을 쓰려고 최상위 함수로 둔다.
fun resultOf(response: PgResponse, attemptId: Long): PaymentResult = when (response) {
	PgResponse.Approved -> PaymentResult.APPROVED
	PgResponse.Declined -> PaymentResult.DECLINED
	PgResponse.RequestError -> {
		// 명세 11절: 요청 오류는 확정 실패로 반영하지 않고 오류 로그를 남긴다. 저절로 수렴하지 않아 사람이 찾을 수 있게 시도 ID를 남긴다.
		log.error("모의 PG가 요청 오류로 응답했다. 결과 불명으로 다룬다. 결제 시도 {}", attemptId)
		PaymentResult.INDETERMINATE
	}
	PgResponse.Processing, PgResponse.NoResponse -> PaymentResult.INDETERMINATE
}
