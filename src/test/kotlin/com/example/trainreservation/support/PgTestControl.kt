package com.example.trainreservation.support

import com.example.trainreservation.payment.FakeOutcome
import com.example.trainreservation.payment.FakePaymentGateway

// 명세 11절 결과 지정과 테스트용 확인 수단. 같은 계약 테스트를 두 구현에 돌리려고 부르는 방법을 하나로 맞춘다(ADR 0006).
interface PgTestControl {
	fun setOutcome(outcome: FakeOutcome)

	fun complete(idempotencyKey: String, approved: Boolean)

	fun approvalCount(attemptId: Long): Int

	// 결과 지정은 전역이고 바꿀 때까지 이어지므로, 테스트가 끝날 때 기본값(승인)으로 되돌린다.
	fun resetOutcome()
}

// 가짜 구현은 테스트가 직접 부른다(명세 11절).
class FakePgTestControl(private val fake: FakePaymentGateway) : PgTestControl {
	override fun setOutcome(outcome: FakeOutcome) {
		fake.nextOutcome = outcome
	}

	override fun complete(idempotencyKey: String, approved: Boolean) {
		fake.complete(idempotencyKey, approved)
	}

	override fun approvalCount(attemptId: Long): Int = fake.approvalCount(attemptId)

	override fun resetOutcome() {
		fake.nextOutcome = FakeOutcome.APPROVE
	}
}
