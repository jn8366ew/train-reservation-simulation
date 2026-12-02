package com.example.trainreservation.payment

import com.example.trainreservation.support.PgTestControl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 명세 11절 계약을 PG 호출 인터페이스로 검증한다(작업 규칙 6절). 두 구현에 같은 테스트를 돌리려고 구현마다 하위 클래스를 둔다.
// 테스트마다 전용 키와 시도 ID를 쓴다.
abstract class PaymentGatewayContractTest {

	abstract val gateway: PaymentGateway

	abstract val control: PgTestControl

	protected val attemptId = Random.nextLong(1_000_000_000L, Long.MAX_VALUE)
	protected val key = "pg-" + UUID.randomUUID()

	@AfterEach
	fun resetOutcome() {
		control.resetOutcome()
	}

	@Test
	fun `M1 같은 키와 같은 내용의 재요청에는 저장된 결과를 돌려준다`() {
		val first = gateway.pay(attemptId, key, 100_000)
		val second = gateway.pay(attemptId, key, 100_000)

		assertEquals(PgResponse.Approved, first)
		assertEquals(PgResponse.Approved, second)
		assertEquals(1, control.approvalCount(attemptId))
	}

	@Test
	fun `M2 같은 키에 다른 내용이면 요청 오류이고 저장된 결과는 바뀌지 않는다`() {
		gateway.pay(attemptId, key, 100_000)

		val conflicting = gateway.pay(attemptId, key, 150_000)

		assertEquals(PgResponse.RequestError, conflicting)
		assertEquals(PgResponse.Approved, gateway.pay(attemptId, key, 100_000))
		assertEquals(1, control.approvalCount(attemptId))
	}

	@Test
	fun `M3 같은 키의 요청이 동시에 와도 승인 효과는 한 번이다`() {
		// 동시 요청 수는 실험 2 문서 3절의 값이다.
		val threads = 8
		val start = CountDownLatch(1)
		val pool = Executors.newFixedThreadPool(threads)
		try {
			val futures = (1..threads).map {
				pool.submit<PgResponse> {
					start.await()
					gateway.pay(attemptId, key, 100_000)
				}
			}
			start.countDown()
			val responses = futures.map { it.get(30, TimeUnit.SECONDS) }

			assertTrue(responses.all { it == PgResponse.Approved || it == PgResponse.Processing }, "$responses")
			assertEquals(1, control.approvalCount(attemptId))
		} finally {
			pool.shutdownNow()
		}
	}

	@Test
	fun `M5 거절로 끝난 시도는 나중에 승인으로 바뀌지 않는다`() {
		control.setOutcome(FakeOutcome.DECLINE)
		assertEquals(PgResponse.Declined, gateway.pay(attemptId, key, 100_000))
		control.setOutcome(FakeOutcome.APPROVE)

		val retried = gateway.pay(attemptId, key, 100_000)

		assertEquals(PgResponse.Declined, retried)
		assertEquals(0, control.approvalCount(attemptId))
	}

	// 아래 둘은 처리 중 응답(M10)과 테스트용 확인 수단이다. 두 구현 모두 결과 지정(처리 중)으로 만든다(명세 11절).

	@Test
	fun `M10·M4 처리 중 응답 - 처리 중인 키의 재요청에도 처리 중으로 응답한다`() {
		control.setOutcome(FakeOutcome.PROCESSING)
		val first = gateway.pay(attemptId, key, 100_000)
		// 결과 설정은 새 키에만 적용된다. 바꿔도 처리 중인 키의 응답은 그대로여야 한다.
		control.setOutcome(FakeOutcome.APPROVE)

		val retried = gateway.pay(attemptId, key, 100_000)

		assertEquals(PgResponse.Processing, first)
		assertEquals(PgResponse.Processing, retried)
		assertEquals(0, control.approvalCount(attemptId))
	}

	@Test
	fun `11절 테스트용 확인 수단, M1 - 처리 중인 요청을 승인으로 끝내면 재요청에 승인을 돌려준다`() {
		control.setOutcome(FakeOutcome.PROCESSING)
		assertEquals(PgResponse.Processing, gateway.pay(attemptId, key, 100_000))

		control.complete(key, approved = true)

		assertEquals(PgResponse.Approved, gateway.pay(attemptId, key, 100_000))
		assertEquals(1, control.approvalCount(attemptId))
	}
}
