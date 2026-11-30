package com.example.trainreservation.payment

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.hold.Hold
import com.example.trainreservation.hold.HoldCreation
import com.example.trainreservation.hold.HoldRepository
import com.example.trainreservation.hold.HoldService
import com.example.trainreservation.hold.HoldStatus
import com.example.trainreservation.hold.PaymentAttemptStatus
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClock
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// 테스트마다 전용 열차와 사용자를 만든다. 단가 50,000원, 선점 2석이다.
@Import(
	TestcontainersConfiguration::class,
	TestClockConfiguration::class,
	InvariantCheck::class,
)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class PaymentTest {

	@Autowired
	lateinit var payments: PaymentService

	@Autowired
	lateinit var holdService: HoldService

	@Autowired
	lateinit var fake: FakePaymentGateway

	@Autowired
	lateinit var trains: TrainRepository

	@Autowired
	lateinit var holds: HoldRepository

	@Autowired
	lateinit var attempts: PaymentAttemptRepository

	@Autowired
	lateinit var reservations: ReservationRepository

	@Autowired
	lateinit var clock: TestClock

	@Autowired
	lateinit var invariants: InvariantCheck

	private val user = "user-" + UUID.randomUUID()

	@AfterEach
	fun tearDown() {
		fake.nextOutcome = FakeOutcome.APPROVE
		invariants.assertAll()
	}

	@Test
	fun `H2·P1·H5·P2 결제 승인 - 선점, 시도, 예약을 한 번에 확정한다`() {
		val train = newTrain()
		val hold = createHold(train)

		val result = payments.start(user, hold.id!!, "pay-1")

		assertEquals(PaymentOutcome.Confirmed, result)
		assertEquals(HoldStatus.CONFIRMED, reload(hold).status)
		val attempt = attempts.findByHoldId(hold.id!!).single()
		assertEquals(PaymentAttemptStatus.SUCCEEDED, attempt.status)
		assertEquals(100_000, attempt.amount)
		assertNotNull(reservations.findByHoldId(hold.id!!))
		assertEquals(8, availableSeats(train))
		assertEquals(1, fake.approvalCount(attempt.id!!))
	}

	@Test
	fun `H2·P1·H6·P3 결제 거절(만료 전) - 선점은 ACTIVE로 돌아오고 좌석은 유지된다`() {
		val train = newTrain()
		val hold = createHold(train)
		fake.nextOutcome = FakeOutcome.DECLINE

		val result = payments.start(user, hold.id!!, "pay-1")

		assertEquals(PaymentOutcome.Failed, result)
		assertEquals(HoldStatus.ACTIVE, reload(hold).status)
		assertEquals(PaymentAttemptStatus.FAILED, attempts.findByHoldId(hold.id!!).single().status)
		assertEquals(8, availableSeats(train))
		assertNull(reservations.findByHoldId(hold.id!!))
	}

	@Test
	fun `12절 결제가 실패해 ACTIVE로 돌아온 뒤 같은 요청 키의 결제 시작이 늦게 다시 도착한다`() {
		val train = newTrain()
		val hold = createHold(train)
		fake.nextOutcome = FakeOutcome.DECLINE
		assertEquals(PaymentOutcome.Failed, payments.start(user, hold.id!!, "pay-1"))
		// PG를 다시 부르면 승인되도록 바꿔 둔다. 선점이 확정되지 않으면 PG 호출이 없었던 것이다.
		fake.nextOutcome = FakeOutcome.APPROVE

		val replay = payments.start(user, hold.id!!, "pay-1")

		assertEquals(PaymentOutcome.Failed, replay)
		assertEquals(1, attempts.findByHoldId(hold.id!!).size)
		assertEquals(HoldStatus.ACTIVE, reload(hold).status)
		assertNull(reservations.findByHoldId(hold.id!!))
	}

	@Test
	fun `4절 허용하지 않는 것 - 소유자가 아닌 사용자의 결제 시작은 거절한다`() {
		val train = newTrain()
		val hold = createHold(train)
		val other = "user-" + UUID.randomUUID()

		val result = payments.start(other, hold.id!!, "pay-1")

		assertEquals(PaymentOutcome.Rejected(PaymentRejection.NOT_OWNER), result)
		assertEquals(0, attempts.findByHoldId(hold.id!!).size)
		assertEquals(HoldStatus.ACTIVE, reload(hold).status)
	}

	private fun newTrain(): Train = trains.save(Train(totalSeats = 10, availableSeats = 10, unitPrice = 50_000))

	private fun createHold(train: Train): Hold {
		clock.now = Instant.parse("2026-12-01T10:00:00Z")
		val key = "key-" + UUID.randomUUID()
		return assertIs<HoldCreation.Created>(holdService.create(user, train.id!!, 2, key)).hold
	}

	private fun reload(hold: Hold): Hold = holds.findById(hold.id!!).orElseThrow()

	private fun availableSeats(train: Train): Int = trains.findById(train.id!!).orElseThrow().availableSeats
}
