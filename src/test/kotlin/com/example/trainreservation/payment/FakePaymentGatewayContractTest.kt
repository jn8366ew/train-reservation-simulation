package com.example.trainreservation.payment

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.support.FakePgTestControl
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.PgTestControl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import kotlin.test.assertEquals

// 공통 계약 테스트를 가짜 구현에 돌리고, 가짜 구현에만 있는 장애 주입(M8, M9)을 더한다(명세 11절).
@Import(TestcontainersConfiguration::class, InvariantCheck::class)
@SpringBootTest
class FakePaymentGatewayContractTest : PaymentGatewayContractTest() {

	@Autowired
	lateinit var fake: FakePaymentGateway

	@Autowired
	lateinit var invariants: InvariantCheck

	override val gateway: PaymentGateway get() = fake

	override val control: PgTestControl get() = FakePgTestControl(fake)

	@AfterEach
	fun resetFailureAndCheckInvariants() {
		fake.failure = FakeFailure.NONE
		invariants.assertAll()
	}

	// 아래 둘은 가짜 구현에만 있는 장애 주입이다. 설정 방식은 실험 4 문서 3절이다.

	@Test
	fun `M8·M1 응답 유실 - 승인은 저장되고 응답만 오지 않는다`() {
		fake.failure = FakeFailure.RESPONSE_LOST
		val lost = gateway.pay(attemptId, key, 100_000)
		// 둘째 응답이 저장된 결과인지 새 결과인지 가르려고 결과를 거절로 바꾼다.
		fake.failure = FakeFailure.NONE
		fake.nextOutcome = FakeOutcome.DECLINE

		val retried = gateway.pay(attemptId, key, 100_000)

		assertEquals(PgResponse.NoResponse, lost)
		assertEquals(PgResponse.Approved, retried)
		assertEquals(1, fake.approvalCount(attemptId))
	}

	@Test
	fun `M9 일시 장애 - 요청이 PG에 도달하지 못해 아무것도 저장되지 않는다`() {
		fake.failure = FakeFailure.UNREACHABLE
		val unreachable = gateway.pay(attemptId, key, 100_000)
		// 저장된 것이 없으면 다음 요청이 처음 처리되어 바꿔 둔 결과(거절)를 받는다.
		fake.failure = FakeFailure.NONE
		fake.nextOutcome = FakeOutcome.DECLINE

		val retried = gateway.pay(attemptId, key, 100_000)

		assertEquals(PgResponse.NoResponse, unreachable)
		assertEquals(PgResponse.Declined, retried)
		assertEquals(0, fake.approvalCount(attemptId))
	}
}
