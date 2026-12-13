package com.example.trainreservation.payment.integration

import com.example.trainreservation.config.PaymentRecoveryProperties
import com.example.trainreservation.hold.domain.Hold
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldResult
import com.example.trainreservation.hold.repository.HoldRepository
import com.example.trainreservation.hold.scheduler.HoldExpirationJob
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.payment.domain.PaymentAttempt
import com.example.trainreservation.payment.domain.PaymentAttemptStatus
import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.dto.result.PaymentBegin
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.gateway.FakeFailure
import com.example.trainreservation.payment.gateway.FakeOutcome
import com.example.trainreservation.payment.gateway.FakePaymentGateway
import com.example.trainreservation.payment.gateway.PgResponse
import com.example.trainreservation.payment.repository.PaymentAttemptRepository
import com.example.trainreservation.payment.scheduler.PaymentRecoveryJob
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// 실험 4 문서 4절의 순서 실행 상황이다. 결제의 세 단계를 따로 불러, 부르지 않은 단계에서 멈춘 것으로 본다.
// 복구 작업은 DB 전체에서 대상을 찾으므로 테스트마다 테이블을 비운다(5절).
// 복구 시각은 설정의 PENDING 복구 기준에서 계산한다. 테스트가 확인하는 것은 경계 규칙이지 숫자가 아니다(4절).
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest
class RecoveryTest {

    @Autowired
    lateinit var payments: PaymentCommandService

    @Autowired
    lateinit var recoveryJob: PaymentRecoveryJob

    @Autowired
    lateinit var expirationJob: HoldExpirationJob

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
    lateinit var properties: PaymentRecoveryProperties

    @Autowired
    lateinit var trainQueries: TrainQueryService

    @Autowired
    lateinit var clock: TestClock

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var invariants: InvariantCheck

    private val user = "user-recovery"

    @BeforeEach
    fun clearTables() {
        // restart identity를 쓰지 않는다. 시도 ID가 다시 1부터 시작하면 모의 PG의 이전 행과 합산된다(실험 3 문서 4절).
        jdbc.execute("truncate table reservation, payment_attempt, hold_seat, seat, hold, train, mock_pg.payment")
        fake.nextOutcome = FakeOutcome.APPROVE
    }

    @AfterEach
    fun tearDown() {
        fake.nextOutcome = FakeOutcome.APPROVE
        fake.failure = FakeFailure.NONE
        invariants.assertAll()
    }

    @Test
    fun `12절 장애 지점 결제 시도를 저장한 뒤 PG 호출 전에 중단, 1절·10절 PENDING 복구 기준 - 기준에 닿으면 복구 작업이 같은 키로 전송하고 반영한다`() {
        val (train, hold) = newHold()
        val started = assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-1")))
        val threshold = createdAt(started).plus(properties.pendingRecoveryThreshold)

        clock.now = threshold.minusSeconds(1)
        val beforeThreshold = recoveryJob.run()

        assertEquals(0, beforeThreshold)
        assertEquals(PaymentAttemptStatus.PENDING, attempt(started).status)
        assertEquals(HoldStatus.PAYING, reload(hold).status)
        assertEquals(0, mockPgRows(started.pgIdempotencyKey))

        clock.now = threshold
        recoveryJob.run()

        assertEquals(HoldStatus.CONFIRMED, reload(hold).status)
        assertEquals(PaymentAttemptStatus.SUCCEEDED, attempt(started).status)
        assertNotNull(reservations.findByHoldId(hold.id))
        assertEquals(8, availableSeats(train))
        assertEquals(1, fake.approvalCount(started.attemptId))
    }

    @Test
    fun `12절 장애 지점 PG가 승인한 뒤 결과 반영 전에 중단, P2·H5, M1 - 복구 작업이 저장된 승인을 받아 예약을 확정한다`() {
        val (train, hold) = newHold()
        val started = assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-1")))
        assertEquals(PgResponse.Approved, payments.requestPg(started))
        // 확정이 저장된 승인에서만 나올 수 있게 한다. 모의 PG가 새로 결과를 정하면 거절이다(실험 4 문서 4절).
        fake.nextOutcome = FakeOutcome.DECLINE

        clock.now = afterThreshold(started)
        recoveryJob.run()

        assertEquals(HoldStatus.CONFIRMED, reload(hold).status)
        assertEquals(PaymentAttemptStatus.SUCCEEDED, attempt(started).status)
        assertNotNull(reservations.findByHoldId(hold.id))
        assertEquals(8, availableSeats(train))
        assertEquals(1, fake.approvalCount(started.attemptId))
    }

    @Test
    fun `12절 모의 PG 계약 같은 PG 멱등 키에 다른 내용, M2, 11절 요청 오류의 처리, P4 - 시도는 FAILED가 되지 않고 UNKNOWN으로 남는다`() {
        val (train, hold) = newHold()
        val started = assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-1")))
        assertEquals(PgResponse.Approved, payments.requestPg(started))
        // 엔티티의 금액은 바꿀 수 없는 값이라(명세 9절) DB를 직접 고쳐 다른 내용을 만든다(명세 12절).
        jdbc.update("update payment_attempt set amount = ? where id = ?", started.amount + 1, started.attemptId)

        clock.now = afterThreshold(started)
        recoveryJob.run()

        assertEquals(PaymentAttemptStatus.UNKNOWN, attempt(started).status)
        assertEquals(HoldStatus.PAYING, reload(hold).status)
        assertNull(reservations.findByHoldId(hold.id))
        assertEquals(8, availableSeats(train))
        assertEquals(1, fake.approvalCount(started.attemptId))
        val stored = jdbc.queryForMap(
            "select amount, status from mock_pg.payment where idempotency_key = ?",
            started.pgIdempotencyKey,
        )
        assertEquals(started.amount, (stored["amount"] as Number).toLong())
        assertEquals("APPROVED", stored["status"])
    }

    @Test
    fun `10절 처리 중 응답, M4, P4·P6·H6 - 처리 중이면 미확정을 유지하고, 거절로 끝나면 복구 작업이 반영한다`() {
        val (train, hold) = newHold()
        fake.nextOutcome = FakeOutcome.PROCESSING
        val started = assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-1")))
        payments.applyResult(started, payments.requestPg(started))
        assertEquals(PaymentAttemptStatus.UNKNOWN, attempt(started).status)

        // 시계를 옮기지 않는다. UNKNOWN은 기준과 상관없이 복구 대상이다(명세 10절, 실험 4 문서 4절).
        val first = recoveryJob.run()

        // 상태만으로는 "재요청했는데 처리 중이라 그대로"와 "집지 않음"이 구분되지 않아 반환값을 본다.
        assertEquals(1, first)
        assertEquals(PaymentAttemptStatus.UNKNOWN, attempt(started).status)
        assertEquals(HoldStatus.PAYING, reload(hold).status)
        assertEquals(8, availableSeats(train))

        fake.complete(started.pgIdempotencyKey, approved = false)
        recoveryJob.run()

        assertEquals(PaymentAttemptStatus.FAILED, attempt(started).status)
        assertEquals(HoldStatus.ACTIVE, reload(hold).status)
        assertEquals(8, availableSeats(train))
        assertNull(reservations.findByHoldId(hold.id))
        assertEquals(0, fake.approvalCount(started.attemptId))
    }

    @Test
    fun `12절 장애 지점 PG 장애가 계속되다가 복구된다, 9절, 10절, P4·P5·H5 - 장애 동안은 UNKNOWN·PAYING으로 남고, 복구되면 만료 후라도 확정한다`() {
        val (train, hold) = newHold()
        fake.failure = FakeFailure.UNREACHABLE

        val outcome = payments.startPayment(StartPaymentCommand(user, hold.id, "pay-1"))

        // 명세 9절: 결과 반영까지 끝낸 뒤 응답하고, 시도가 미확정이면 "확인 중"이다. 응답 없음은 결과 불명이라 P4로 UNKNOWN이 된다.
        assertEquals(PaymentOutcome.Checking(PaymentAttemptStatus.UNKNOWN), outcome)
        val attempt = attempts.findByHoldIdAndRequestKey(hold.id, "pay-1")!!

        clock.now = attempt.createdAt.plus(properties.pendingRecoveryThreshold).plusSeconds(1)
        val first = recoveryJob.run()

        // 상태만으로는 "재요청했는데 장애라 그대로"와 "집지 않음"이 구분되지 않아 반환값을 본다(실험 4 문서 4절).
        assertEquals(1, first)
        assertEquals(PaymentAttemptStatus.UNKNOWN, reloadAttempt(attempt).status)
        assertEquals(HoldStatus.PAYING, reload(hold).status)
        assertEquals(8, availableSeats(train))
        // M9는 요청이 PG에 도달하지 않은 것이라 모의 PG에 아무것도 남지 않는다.
        assertEquals(0, mockPgRows(attempt.pgIdempotencyKey))

        clock.now = Instant.parse("2026-12-01T10:06:00Z")
        val expired = expirationJob.run()

        // 만료 작업은 ACTIVE만 후보로 고른다. 결과 불명인 동안 좌석은 반환되지 않는다(명세 10절).
        assertEquals(0, expired)
        assertEquals(PaymentAttemptStatus.UNKNOWN, reloadAttempt(attempt).status)
        assertEquals(HoldStatus.PAYING, reload(hold).status)
        assertEquals(8, availableSeats(train))

        fake.failure = FakeFailure.NONE
        // 시계를 되돌리지 않는다. 만료 후의 승인 확정을 보려는 것이다(실험 4 문서 4절).
        recoveryJob.run()

        assertEquals(PaymentAttemptStatus.SUCCEEDED, reloadAttempt(attempt).status)
        assertEquals(HoldStatus.CONFIRMED, reload(hold).status)
        assertNotNull(reservations.findByHoldId(hold.id))
        assertEquals(8, availableSeats(train))
        assertEquals(1, fake.approvalCount(attempt.id!!))
    }

    private fun reloadAttempt(attempt: PaymentAttempt): PaymentAttempt = attempts.findById(attempt.id!!).orElseThrow()

    private fun newHold(): Pair<Train, HoldResult> {
        clock.now = Instant.parse("2026-12-01T10:00:00Z")
        val train =
            saveTrainWithSeats(
                trains,
                jdbc,
                ALL_SEAT_NUMBERS.take(10),
                unitPrice = 30_000,
                firstClassUnitPrice = 50_000,
            )
        val hold = assertIs<HoldCreation.Created>(
            holdService.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2"), requestKey = "hold-1")),
        ).hold
        return train to hold
    }

    private fun attempt(started: PaymentBegin.Started): PaymentAttempt =
        attempts.findById(started.attemptId).orElseThrow()

    private fun createdAt(started: PaymentBegin.Started): Instant = attempt(started).createdAt

    private fun afterThreshold(started: PaymentBegin.Started): Instant =
        createdAt(started).plus(properties.pendingRecoveryThreshold).plusSeconds(1)

    // "모의 PG에 행이 없다"는 승인 효과 0회로 가릴 수 없다. 처리 중인 행도 0회다. 테스트 확인 수단이라 직접 읽는다.
    private fun mockPgRows(key: String): Int =
        jdbc.queryForObject("select count(*) from mock_pg.payment where idempotency_key = ?", Int::class.java, key)!!

    private fun reload(hold: HoldResult): Hold = holds.findById(hold.id).orElseThrow()

    private fun availableSeats(train: Train): Int = trainQueries.getAvailableSeats(train.id!!)!!
}
