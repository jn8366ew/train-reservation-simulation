package com.example.trainreservation.payment

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.support.InvariantCheck
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 명세 11절 계약을 PG 호출 인터페이스로 검증한다(작업 규칙 6절). 테스트마다 전용 키와 시도 ID를 쓴다.
@Import(TestcontainersConfiguration::class, InvariantCheck::class)
@SpringBootTest
class FakePaymentGatewayContractTest {

	@Autowired
	lateinit var fake: FakePaymentGateway

	@Autowired
	lateinit var invariants: InvariantCheck

	private val gateway: PaymentGateway get() = fake
	private val attemptId = Random.nextLong(1_000_000_000L, Long.MAX_VALUE)
	private val key = "pg-" + UUID.randomUUID()

	@AfterEach
	fun tearDown() {
		fake.nextOutcome = FakeOutcome.APPROVE
		fake.failure = FakeFailure.NONE
		invariants.assertAll()
	}

	@Test
	fun `M1 같은 키와 같은 내용의 재요청에는 저장된 결과를 돌려준다`() {
		val first = gateway.pay(attemptId, key, 100_000)
		val second = gateway.pay(attemptId, key, 100_000)

		assertEquals(PgResponse.Approved, first)
		assertEquals(PgResponse.Approved, second)
		assertEquals(1, fake.approvalCount(attemptId))
	}

	@Test
	fun `M2 같은 키에 다른 내용이면 요청 오류이고 저장된 결과는 바뀌지 않는다`() {
		gateway.pay(attemptId, key, 100_000)

		val conflicting = gateway.pay(attemptId, key, 150_000)

		assertEquals(PgResponse.RequestError, conflicting)
		assertEquals(PgResponse.Approved, gateway.pay(attemptId, key, 100_000))
		assertEquals(1, fake.approvalCount(attemptId))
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
			assertEquals(1, fake.approvalCount(attemptId))
		} finally {
			pool.shutdownNow()
		}
	}

	@Test
	fun `M5 거절로 끝난 시도는 나중에 승인으로 바뀌지 않는다`() {
		fake.nextOutcome = FakeOutcome.DECLINE
		assertEquals(PgResponse.Declined, gateway.pay(attemptId, key, 100_000))
		fake.nextOutcome = FakeOutcome.APPROVE

		val retried = gateway.pay(attemptId, key, 100_000)

		assertEquals(PgResponse.Declined, retried)
		assertEquals(0, fake.approvalCount(attemptId))
	}

	// 아래 넷은 장애 주입(명세 11절)과 테스트용 완료 수단이다. 설정 방식은 실험 4 문서 3절이다.

	@Test
	fun `M10·M4 처리 중 응답 - 처리 중인 키의 재요청에도 처리 중으로 응답한다`() {
		fake.nextOutcome = FakeOutcome.PROCESSING
		val first = gateway.pay(attemptId, key, 100_000)
		// 결과 설정은 새 키에만 적용된다. 바꿔도 처리 중인 키의 응답은 그대로여야 한다.
		fake.nextOutcome = FakeOutcome.APPROVE

		val retried = gateway.pay(attemptId, key, 100_000)

		assertEquals(PgResponse.Processing, first)
		assertEquals(PgResponse.Processing, retried)
		assertEquals(0, fake.approvalCount(attemptId))
	}

	@Test
	fun `11절 테스트용 확인 수단, M1 - 처리 중인 요청을 승인으로 끝내면 재요청에 승인을 돌려준다`() {
		fake.nextOutcome = FakeOutcome.PROCESSING
		assertEquals(PgResponse.Processing, gateway.pay(attemptId, key, 100_000))

		fake.complete(key, approved = true)

		assertEquals(PgResponse.Approved, gateway.pay(attemptId, key, 100_000))
		assertEquals(1, fake.approvalCount(attemptId))
	}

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
