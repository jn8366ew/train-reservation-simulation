package com.example.trainreservation.payment.concurrency

import com.example.trainreservation.config.PaymentRecoveryProperties
import com.example.trainreservation.hold.domain.Hold
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldResult
import com.example.trainreservation.hold.repository.HoldRepository
import com.example.trainreservation.hold.scheduler.HoldExpirationJob
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.payment.domain.PaymentAttemptStatus
import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.dto.result.PaymentBegin
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.dto.result.PaymentRejection
import com.example.trainreservation.payment.gateway.FakeOutcome
import com.example.trainreservation.payment.gateway.FakePaymentGateway
import com.example.trainreservation.payment.repository.PaymentAttemptRepository
import com.example.trainreservation.payment.scheduler.PaymentRecoveryJob
import com.example.trainreservation.payment.service.PaymentCommandService
import com.example.trainreservation.reservation.repository.ReservationRepository
import com.example.trainreservation.support.clock.TestClock
import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.concurrency.runConcurrently
import com.example.trainreservation.support.container.TestcontainersConfiguration
import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.domain.Train
import com.example.trainreservation.train.repository.TrainRepository
import com.example.trainreservation.train.service.TrainQueryService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

// 설정값(좌석 수, 요청 수, 반복 수)과 판정은 실험 3 문서 3~4절의 값이다.
// 반복마다 테이블을 비운다(4절). 만료 작업이 DB 전체에서 후보를 찾고, 모의 PG가 attempt_id로 승인 효과를 묶어 세기 때문이다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest
class ConcurrentPaymentTest {

    @Autowired
    lateinit var payments: PaymentCommandService

    @Autowired
    lateinit var holdService: HoldCommandService

    @Autowired
    lateinit var expirationJob: HoldExpirationJob

    @Autowired
    lateinit var recoveryJob: PaymentRecoveryJob

    @Autowired
    lateinit var properties: PaymentRecoveryProperties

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
    lateinit var clock: TestClock

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var invariants: InvariantCheck

    private val user = "user-" + UUID.randomUUID()

    @BeforeEach
    fun clearTables() {
        // restart identity를 쓰지 않는다. 시도 ID가 다시 1부터 시작하면 모의 PG의 이전 행과 합산된다(4절).
        jdbc.execute("truncate table reservation, payment_attempt, hold_seat, seat, hold, train, mock_pg.payment")
        fake.nextOutcome = FakeOutcome.APPROVE
    }

    @AfterEach
    fun checkInvariants() = invariants.assertAll()

    @RepeatedTest(20)
    fun `12절 결제 시작과 만료 작업의 경합, H2·H3 - 둘 가운데 하나만 성공한다`() {
        val (train, hold) = newHold()
        val expiresAt = hold.expiresAt

        val results = runConcurrently(
            listOf(
                { clock.at(expiresAt.minusSeconds(1)) { payments.begin(StartPaymentCommand(user, hold.id, "pay-1")) } },
                { clock.at(expiresAt) { expirationJob.run() } },
            ),
        )

        val summary = results.toString()
        assertNoExceptions(results, summary)
        // 두 작업의 반환 타입이 달라 결과 목록의 타입은 Any다. 결제 쪽 결과만 꺼내 확인한다.
        val outcome = when (val begun = assertIs<PaymentBegin>(results[0].getOrThrow())) {
            is PaymentBegin.Started -> {
                assertEquals(HoldStatus.PAYING, reload(hold).status, summary)
                assertEquals(
                    listOf(PaymentAttemptStatus.PENDING),
                    attempts.findByHoldId(hold.id).map {
                        it.status
                    },
                    summary,
                )
                assertEquals(98, availableSeats(train), summary)
                "결제가 이김"
            }

            is PaymentBegin.Rejected -> {
                assertEquals(PaymentRejection.NOT_PAYABLE, begun.reason, summary)
                assertEquals(HoldStatus.EXPIRED, reload(hold).status, summary)
                assertEquals(0, attempts.findByHoldId(hold.id).size, summary)
                assertEquals(100, availableSeats(train), summary)
                "만료가 이김"
            }

            is PaymentBegin.Existing -> fail("새 요청 키인데 기존 시도가 있다: $summary")
        }
        // 운영용이 아니라 실험 판단용 출력이다. 결과별 횟수를 실험 문서 6절에 적으려고 남긴다. 단언하지 않는다(3절).
        println("결제·만료 경합: $outcome")
    }

    @RepeatedTest(20)
    fun `12절 결제 시작 동시 요청(서로 다른 요청 키), H2, I4 - H2는 한 번만 성공하고 미확정 시도는 한 건이다`() {
        val (train, hold) = newHold()

        val results = runConcurrently(
            (1..8).map { i ->
                { payments.begin(StartPaymentCommand(user, hold.id, "pay-$i")) }
            },
        )

        val summary = summarize(results)
        assertNoExceptions(results, summary)
        val begun = results.map { it.getOrThrow() }
        val started = begun.filterIsInstance<PaymentBegin.Started>()
        assertEquals(1, started.size, summary)
        assertTrue(
            begun.filterIsInstance<PaymentBegin.Rejected>().count { it.reason == PaymentRejection.NOT_PAYABLE } == 7,
            "나머지 7건은 Rejected(NOT_PAYABLE)이어야 한다: $summary",
        )
        val reloaded = reload(hold)
        assertEquals(HoldStatus.PAYING, reloaded.status, summary)
        val open = attempts.findByHoldId(hold.id).filter {
            it.status == PaymentAttemptStatus.PENDING ||
                it.status == PaymentAttemptStatus.UNKNOWN
        }
        assertEquals(listOf(started.single().attemptId), open.map { it.id }, summary)
        assertEquals(started.single().attemptId, reloaded.currentAttemptId, summary)
        assertEquals(98, availableSeats(train), summary)
    }

    @RepeatedTest(20)
    fun `12절 같은 요청 키의 결제 시작 동시 요청, 5절, I8, I9 - 결제 시도는 한 건이고 승인 효과는 한 번이다`() {
        val (_, hold) = newHold()

        val results = runConcurrently(
            (1..8).map {
                { payments.startPayment(StartPaymentCommand(user, hold.id, "pay-1")) }
            },
        )

        val summary = summarize(results)
        assertNoExceptions(results, summary)
        // 응답에는 시도 ID가 없다. 시도가 한 건이고 거절과 예외가 없으면 모든 응답이 그 시도를 가리킨다(3절).
        val attempt = attempts.findByHoldIdAndRequestKey(hold.id, "pay-1")
        assertEquals(1, attempts.findByHoldId(hold.id).size, summary)
        assertTrue(results.none { it.getOrNull() is PaymentOutcome.Rejected }, "거절 응답이 없어야 한다: $summary")
        assertEquals(HoldStatus.CONFIRMED, reload(hold).status, summary)
        assertTrue(reservations.findByHoldId(hold.id) != null, "예약이 한 건 있어야 한다: $summary")
        assertEquals(1, fake.approvalCount(attempt!!.id!!), summary)
    }

    // 설정과 판정은 실험 4 문서 4~5절의 값이다. 통과 조건은 최종 상태다. 한쪽이 처리 중(M4)을 받으면 P4 뒤에 P5가 일어나 반영 횟수는 고정되지 않는다.
    @RepeatedTest(20)
    fun `12절 최초 PG 호출과 복구 재요청의 경합 - 승인 효과는 한 번이고, 확정 결과의 반영도 한 번이고, 예약은 한 건이다`() {
        val (train, hold) = newHold()
        val started = assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-1")))
        val createdAt = attempts.findById(started.attemptId).orElseThrow().createdAt
        val recoveryAt = createdAt.plus(properties.pendingRecoveryThreshold).plusSeconds(1)

        val results = runConcurrently(
            listOf(
                // 최초 호출. 출력할 PG 응답을 돌려받는다. 결과 반영의 반환값으로는 어느 쪽이 먼저 반영했는지 가릴 수 없다(4절).
                { payments.requestPg(started).also { payments.applyResult(started, it) } },
                { clock.at(recoveryAt) { recoveryJob.run() } },
            ),
        )

        val summary = results.toString()
        assertNoExceptions(results, summary)
        assertEquals(HoldStatus.CONFIRMED, reload(hold).status, summary)
        assertEquals(PaymentAttemptStatus.SUCCEEDED, attempts.findById(started.attemptId).orElseThrow().status, summary)
        assertTrue(reservations.findByHoldId(hold.id) != null, "예약이 한 건 있어야 한다: $summary")
        assertEquals(98, availableSeats(train), summary)
        assertEquals(1, fake.approvalCount(started.attemptId), summary)
        // 운영용이 아니라 실험 판단용 출력이다. 결과별 횟수를 실험 문서 8절에 적으려고 남긴다. 단언하지 않는다(4절).
        println("최초 호출·복구 경합: 최초 PG 응답=${results[0].getOrNull()}, 복구 재요청 수=${results[1].getOrNull()}")
    }

    // 선점은 운영 경로로 만든다. 만료 시각은 돌려받은 선점에서 읽고 설정값을 테스트에 다시 적지 않는다(실험 3 문서 3절).
    private fun newHold(): Pair<Train, HoldResult> {
        clock.now = Instant.parse("2026-12-01T10:00:00Z")
        val train =
            saveTrainWithSeats(
                trains,
                jdbc,
                ALL_SEAT_NUMBERS.take(100),
                unitPrice = 30_000,
                firstClassUnitPrice = 50_000,
            )
        val hold = assertIs<HoldCreation.Created>(
            holdService.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2"), requestKey = "hold-1")),
        ).hold
        return train to hold
    }

    private fun reload(hold: HoldResult): Hold = holds.findById(hold.id).orElseThrow()

    private fun availableSeats(train: Train): Int = trainQueries.getAvailableSeats(train.id!!)!!

    private fun assertNoExceptions(results: List<Result<*>>, summary: String) {
        val failures = results.mapNotNull { it.exceptionOrNull() }
        assertTrue(failures.isEmpty(), "워커 스레드 예외 ${failures.size}건: $summary\n첫 예외: ${failures.firstOrNull()}")
    }

    // 실패 모양을 실험 문서 6절에 기록하려고 결과 종류별 건수를 단언 메시지에 싣는다.
    private fun summarize(results: List<Result<*>>): String = results.groupingBy { result ->
        result.fold(onSuccess = { it.toString() }, onFailure = { it::class.simpleName ?: "Exception" })
    }.eachCount().toString()
}
