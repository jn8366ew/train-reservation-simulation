package com.example.trainreservation.payment

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.hold.Hold
import com.example.trainreservation.hold.HoldCreation
import com.example.trainreservation.hold.HoldRepository
import com.example.trainreservation.hold.HoldService
import com.example.trainreservation.hold.HoldStatus
import com.example.trainreservation.hold.PaymentAttemptStatus
import com.example.trainreservation.hold.SeatStock
import com.example.trainreservation.support.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClock
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.support.saveTrainWithSeats
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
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
	lateinit var seatStock: SeatStock

	@Autowired
	lateinit var jdbc: JdbcTemplate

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

	// 아래 셋은 실험 3 문서 3절의 순서 실행 상황이다. 결제의 세 단계를 따로 불러 단계 사이에 시계와 응답을 끼운다.

	@Test
	fun `H7 12절 확정 실패를 확인했는데 판정 시각이 만료 후다 - 만료 처리하고 좌석을 반환한다`() {
		val train = newTrain()
		val hold = createHold(train)
		clock.now = Instant.parse("2026-12-01T10:01:00Z")
		val started = assertIs<PaymentBegin.Started>(payments.begin(user, hold.id!!, "pay-1"))
		fake.nextOutcome = FakeOutcome.DECLINE
		val response = payments.requestPg(started)
		// 만료 시각(10:05)과 같은 경계값은 전이 함수 테스트가 맡는다. 여기서 보는 것은 묶음 저장이다.
		clock.now = Instant.parse("2026-12-01T10:06:00Z")

		val result = payments.applyResult(started, response)

		assertEquals(PaymentOutcome.Failed, result)
		assertEquals(HoldStatus.EXPIRED, reload(hold).status)
		assertEquals(PaymentAttemptStatus.FAILED, attempts.findById(started.attemptId).orElseThrow().status)
		assertEquals(10, availableSeats(train))
	}

	@Test
	fun `12절 이전 결제 시도의 응답이 늦게 도착한다 - 시도 ID가 현재 시도와 달라 선점에 반영하지 않는다`() {
		val train = newTrain()
		val hold = createHold(train)
		val first = assertIs<PaymentBegin.Started>(payments.begin(user, hold.id!!, "pay-1"))
		fake.nextOutcome = FakeOutcome.DECLINE
		val firstResponse = payments.requestPg(first)
		assertEquals(PaymentOutcome.Failed, payments.applyResult(first, firstResponse))
		val second = assertIs<PaymentBegin.Started>(payments.begin(user, hold.id!!, "pay-2"))

		// 이전 시도가 FAILED가 되는 길은 거절 응답뿐이므로, 늦게 오는 응답은 같은 거절이다(실험 3 문서 5절).
		payments.applyResult(first, firstResponse)

		val reloaded = reload(hold)
		assertEquals(HoldStatus.PAYING, reloaded.status)
		assertEquals(second.attemptId, reloaded.currentAttemptId)
		assertEquals(PaymentAttemptStatus.PENDING, attempts.findById(second.attemptId).orElseThrow().status)
		assertEquals(PaymentAttemptStatus.FAILED, attempts.findById(first.attemptId).orElseThrow().status)
		assertEquals(8, availableSeats(train))
	}

	@Test
	fun `12절 결과 반영이 중복 실행된다 - 두 번째 실행은 효과가 없다`() {
		val train = newTrain()
		val hold = createHold(train)
		val started = assertIs<PaymentBegin.Started>(payments.begin(user, hold.id!!, "pay-1"))
		val response = payments.requestPg(started)
		assertEquals(PaymentOutcome.Confirmed, payments.applyResult(started, response))

		val second = payments.applyResult(started, response)

		assertEquals(PaymentOutcome.Confirmed, second)
		assertEquals(HoldStatus.CONFIRMED, reload(hold).status)
		assertEquals(PaymentAttemptStatus.SUCCEEDED, attempts.findById(started.attemptId).orElseThrow().status)
		assertNotNull(reservations.findByHoldId(hold.id!!))
		assertEquals(8, availableSeats(train))
		assertEquals(1, fake.approvalCount(started.attemptId))
	}

	private fun newTrain(): Train = saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS.take(10), 50_000)

	private fun createHold(train: Train): Hold {
		clock.now = Instant.parse("2026-12-01T10:00:00Z")
		val key = "key-" + UUID.randomUUID()
		return assertIs<HoldCreation.Created>(holdService.create(user, train.id!!, listOf("A1", "A2"), key)).hold
	}

	private fun reload(hold: Hold): Hold = holds.findById(hold.id!!).orElseThrow()

	private fun availableSeats(train: Train): Int = seatStock.available(train.id!!)!!
}
