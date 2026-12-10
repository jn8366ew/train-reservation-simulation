package com.example.trainreservation.payment

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.hold.HoldCreation
import com.example.trainreservation.hold.HoldService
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
	lateinit var payments: PaymentService

	@Autowired
	lateinit var holdService: HoldService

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
		val train = saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS.take(10), unitPrice = 30_000, firstClassUnitPrice = 50_000)
		val userA = "user-" + UUID.randomUUID()
		val userB = "user-" + UUID.randomUUID()
		val holdA = reserve(userA, train, listOf("A1", "A2"))
		reserve(userB, train, listOf("A3", "A4"))

		val result = queries.myReservations(userA)

		assertEquals(listOf(holdA), result.map { it.holdId })
	}

	private fun reserve(user: String, train: Train, seats: List<String>): Long {
		val hold = assertIs<HoldCreation.Created>(holdService.create(user, train.id!!, seats, "key-" + UUID.randomUUID())).hold
		assertEquals(PaymentOutcome.Confirmed, payments.start(user, hold.id!!, "pay-1"))
		return hold.id!!
	}
}
