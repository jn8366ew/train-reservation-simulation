package com.example.trainreservation.payment.integration

import com.example.trainreservation.hold.domain.Hold
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldResult
import com.example.trainreservation.hold.repository.HoldRepository
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.payment.domain.PaymentAttemptStatus
import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.dto.result.PaymentBegin
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.dto.result.PaymentRejection
import com.example.trainreservation.payment.gateway.FakeOutcome
import com.example.trainreservation.payment.gateway.FakePaymentGateway
import com.example.trainreservation.payment.repository.PaymentAttemptRepository
import com.example.trainreservation.payment.service.PaymentCommandService
import com.example.trainreservation.reservation.repository.ReservationRepository
import com.example.trainreservation.support.clock.TestClock
import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.container.TestcontainersConfiguration
import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.domain.Train
import com.example.trainreservation.train.repository.TrainRepository
import com.example.trainreservation.train.service.TrainQueryService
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

// 테스트마다 전용 열차와 사용자를 만든다. 기존 사례의 열차는 특등 A1~A10(특등 50,000원)이고 특등 A1·A2를 선점한다.
// 혼합 등급 사례(명세 12절)의 열차는 특등 A1과 일반 F1(일반 30,000원, 특등 50,000원)이고 두 좌석을 함께 선점한다.
@Import(
    TestcontainersConfiguration::class,
    TestClockConfiguration::class,
    InvariantCheck::class,
)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class PaymentTest {

    @Autowired
    lateinit var payments: PaymentCommandService

    @Autowired
    lateinit var holdService: HoldCommandService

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
    lateinit var trainQueries: TrainQueryService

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

        val result = payments.startPayment(StartPaymentCommand(user, hold.id, "pay-1"))

        assertEquals(PaymentOutcome.Confirmed, result)
        assertEquals(HoldStatus.CONFIRMED, reload(hold).status)
        val attempt = attempts.findByHoldId(hold.id).single()
        assertEquals(PaymentAttemptStatus.SUCCEEDED, attempt.status)
        assertEquals(100_000, attempt.amount)
        assertNotNull(reservations.findByHoldId(hold.id))
        assertEquals(8, availableSeats(train))
        assertEquals(1, fake.approvalCount(attempt.id!!))
    }

    @Test
    fun `H2·P1·H6·P3 결제 거절(만료 전) - 선점은 ACTIVE로 돌아오고 좌석은 유지된다`() {
        val train = newTrain()
        val hold = createHold(train)
        fake.nextOutcome = FakeOutcome.DECLINE

        val result = payments.startPayment(StartPaymentCommand(user, hold.id, "pay-1"))

        assertEquals(PaymentOutcome.Failed, result)
        assertEquals(HoldStatus.ACTIVE, reload(hold).status)
        assertEquals(PaymentAttemptStatus.FAILED, attempts.findByHoldId(hold.id).single().status)
        assertEquals(8, availableSeats(train))
        assertNull(reservations.findByHoldId(hold.id))
    }

    @Test
    fun `12절 결제가 실패해 ACTIVE로 돌아온 뒤 같은 요청 키의 결제 시작이 늦게 다시 도착한다`() {
        val train = newTrain()
        val hold = createHold(train)
        fake.nextOutcome = FakeOutcome.DECLINE
        assertEquals(PaymentOutcome.Failed, payments.startPayment(StartPaymentCommand(user, hold.id, "pay-1")))
        // PG를 다시 부르면 승인되도록 바꿔 둔다. 선점이 확정되지 않으면 PG 호출이 없었던 것이다.
        fake.nextOutcome = FakeOutcome.APPROVE

        val replay = payments.startPayment(StartPaymentCommand(user, hold.id, "pay-1"))

        assertEquals(PaymentOutcome.Failed, replay)
        assertEquals(1, attempts.findByHoldId(hold.id).size)
        assertEquals(HoldStatus.ACTIVE, reload(hold).status)
        assertNull(reservations.findByHoldId(hold.id))
    }

    @Test
    fun `4절 허용하지 않는 것 - 소유자가 아닌 사용자의 결제 시작은 거절한다`() {
        val train = newTrain()
        val hold = createHold(train)
        val other = "user-" + UUID.randomUUID()

        val result = payments.startPayment(StartPaymentCommand(other, hold.id, "pay-1"))

        assertEquals(PaymentOutcome.Rejected(PaymentRejection.NOT_OWNER), result)
        assertEquals(0, attempts.findByHoldId(hold.id).size)
        assertEquals(HoldStatus.ACTIVE, reload(hold).status)
    }

    // 아래 셋은 실험 3 문서 3절의 순서 실행 상황이다. 결제의 세 단계를 따로 불러 단계 사이에 시계와 응답을 끼운다.

    @Test
    fun `H7 12절 확정 실패를 확인했는데 판정 시각이 만료 후다 - 만료 처리하고 좌석을 반환한다`() {
        val train = newTrain()
        val hold = createHold(train)
        clock.now = Instant.parse("2026-12-01T10:01:00Z")
        val started = assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-1")))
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
        val first = assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-1")))
        fake.nextOutcome = FakeOutcome.DECLINE
        val firstResponse = payments.requestPg(first)
        assertEquals(PaymentOutcome.Failed, payments.applyResult(first, firstResponse))
        val second = assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-2")))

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
        val started = assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-1")))
        val response = payments.requestPg(started)
        assertEquals(PaymentOutcome.Confirmed, payments.applyResult(started, response))

        val second = payments.applyResult(started, response)

        assertEquals(PaymentOutcome.Confirmed, second)
        assertEquals(HoldStatus.CONFIRMED, reload(hold).status)
        assertEquals(PaymentAttemptStatus.SUCCEEDED, attempts.findById(started.attemptId).orElseThrow().status)
        assertNotNull(reservations.findByHoldId(hold.id))
        assertEquals(8, availableSeats(train))
        assertEquals(1, fake.approvalCount(started.attemptId))
    }

    @Test
    fun `12절 혼합 등급의 금액 - 특등 A1과 일반 F1을 한 선점으로 잡고 결제하면 선점 금액과 PG 결제 금액이 80,000원이다`() {
        // 명세 13절: 일반석 30,000원, 특등석 50,000원. A1은 특등, F1은 일반이다(명세 1절).
        val train =
            saveTrainWithSeats(trains, jdbc, listOf("A1", "F1"), unitPrice = 30_000, firstClassUnitPrice = 50_000)
        clock.now = Instant.parse("2026-12-01T10:00:00Z")
        val hold = assertIs<HoldCreation.Created>(
            holdService.createHold(
                CreateHoldCommand(
                    user,
                    train.id!!,
                    listOf("A1", "F1"),
                    "key-" + UUID.randomUUID(),
                ),
            ),
        ).hold

        val result = payments.startPayment(StartPaymentCommand(user, hold.id, "pay-1"))

        assertEquals(PaymentOutcome.Confirmed, result)
        assertEquals(80_000, reload(hold).amount)
        val attempt = attempts.findByHoldId(hold.id).single()
        assertEquals(80_000, attempt.amount)
        // PG에 보낸 금액은 가짜 PG가 받은 요청을 저장한 행에서 읽는다. 시도의 금액만으로는 PG에 간 값을 알 수 없다.
        val pgAmount = jdbc.queryForObject(
            "select amount from mock_pg.payment where idempotency_key = ?",
            Long::class.java,
            attempt.pgIdempotencyKey,
        )
        assertEquals(80_000, pgAmount)
        assertEquals(HoldStatus.CONFIRMED, reload(hold).status)
        assertNotNull(reservations.findByHoldId(hold.id))
    }

    private fun newTrain(): Train =
        saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS.take(10), unitPrice = 30_000, firstClassUnitPrice = 50_000)

    private fun createHold(train: Train): HoldResult {
        clock.now = Instant.parse("2026-12-01T10:00:00Z")
        val key = "key-" + UUID.randomUUID()
        return assertIs<HoldCreation.Created>(
            holdService.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2"), key)),
        ).hold
    }

    private fun reload(hold: HoldResult): Hold = holds.findById(hold.id).orElseThrow()

    private fun availableSeats(train: Train): Int = trainQueries.getAvailableSeats(train.id!!)!!
}
