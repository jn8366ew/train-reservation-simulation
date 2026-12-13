package com.example.trainreservation.reservation.integration

import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.service.PaymentCommandService
import com.example.trainreservation.reservation.service.ReservationQueryService
import com.example.trainreservation.support.clock.TestClock
import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.container.TestcontainersConfiguration
import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.domain.Train
import com.example.trainreservation.train.repository.TrainRepository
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

@Import(
    TestcontainersConfiguration::class,
    TestClockConfiguration::class,
    InvariantCheck::class,
)
@SpringBootTest
class MyReservationsTest {

    @Autowired
    lateinit var queries: ReservationQueryService

    @Autowired
    lateinit var payments: PaymentCommandService

    @Autowired
    lateinit var holdService: HoldCommandService

    @Autowired
    lateinit var trains: TrainRepository

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var clock: TestClock

    @Autowired
    lateinit var invariants: InvariantCheck

    @AfterEach
    fun tearDown() {
        invariants.assertAll()
    }

    @Test
    fun `4절 허용하지 않는 것 - 내 예약 조회는 다른 사용자의 예약을 돌려주지 않는다`() {
        clock.now = Instant.parse("2026-12-01T10:00:00Z")
        val train =
            saveTrainWithSeats(
                trains,
                jdbc,
                ALL_SEAT_NUMBERS.take(10),
                unitPrice = 30_000,
                firstClassUnitPrice = 50_000,
            )
        val userA = "user-" + UUID.randomUUID()
        val userB = "user-" + UUID.randomUUID()
        val holdA = reserve(userA, train, listOf("A1", "A2"))
        reserve(userB, train, listOf("A3", "A4"))

        val result = queries.getMyReservations(userA)

        assertEquals(listOf(holdA), result.map { it.holdId })
    }

    private fun reserve(user: String, train: Train, seats: List<String>): Long {
        val hold = assertIs<HoldCreation.Created>(
            holdService.createHold(CreateHoldCommand(user, train.id!!, seats, "key-" + UUID.randomUUID())),
        ).hold
        assertEquals(PaymentOutcome.Confirmed, payments.startPayment(StartPaymentCommand(user, hold.id, "pay-1")))
        return hold.id
    }
}
