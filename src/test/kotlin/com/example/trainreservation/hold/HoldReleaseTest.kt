package com.example.trainreservation.hold

import com.example.trainreservation.TestcontainersConfiguration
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

// 테스트마다 전용 열차와 사용자를 만든다. 만료 작업은 테스트가 직접 부른다(작업 규칙 6절).
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class HoldReleaseTest {

	@Autowired
	lateinit var service: HoldService

	@Autowired
	lateinit var expirationJob: ExpirationJob

	@Autowired
	lateinit var trains: TrainRepository

	@Autowired
	lateinit var holds: HoldRepository

	@Autowired
	lateinit var clock: TestClock

	@Autowired
	lateinit var invariants: InvariantCheck

	private val user = "user-" + UUID.randomUUID()

	@AfterEach
	fun checkInvariants() = invariants.assertAll()

	@Test
	fun `H4 취소 - 선점을 취소하고 좌석을 반환한다`() {
		val train = newTrain(totalSeats = 10)
		val hold = createHold(train, user, seats = 2, at = "2026-12-01T10:00:00Z")

		val result = service.cancel(user, hold.id!!)

		assertIs<HoldCancellation.Cancelled>(result)
		assertEquals(HoldStatus.CANCELLED, reload(hold).status)
		assertEquals(10, availableSeats(train))
	}

	@Test
	fun `4절 허용하지 않는 것 - 소유자가 아닌 사용자의 취소는 거절한다`() {
		val train = newTrain(totalSeats = 10)
		val hold = createHold(train, user, seats = 2, at = "2026-12-01T10:00:00Z")
		val other = "user-" + UUID.randomUUID()

		val result = service.cancel(other, hold.id!!)

		assertEquals(HoldCancellation.Rejected(CancelRejection.NOT_OWNER), result)
		assertEquals(HoldStatus.ACTIVE, reload(hold).status)
		assertEquals(8, availableSeats(train))
	}

	@Test
	fun `H3 만료 작업 - 판정 시각이 만료 시각과 같은 선점부터 만료한다`() {
		val train = newTrain(totalSeats = 10)
		val expiring = createHold(train, user, seats = 2, at = "2026-12-01T10:00:00Z")
		val remaining = createHold(train, user, seats = 2, at = "2026-12-01T10:01:00Z")
		clock.now = Instant.parse("2026-12-01T10:05:00Z")

		expirationJob.run()

		assertEquals(HoldStatus.EXPIRED, reload(expiring).status)
		assertEquals(HoldStatus.ACTIVE, reload(remaining).status)
		assertEquals(8, availableSeats(train))
	}

	@Test
	fun `12절 만료 처리가 중복 실행된다 - 두 번째 실행은 효과가 없다`() {
		val train = newTrain(totalSeats = 10)
		val hold = createHold(train, user, seats = 2, at = "2026-12-01T10:00:00Z")
		clock.now = Instant.parse("2026-12-01T10:05:00Z")
		expirationJob.run()
		val afterFirst = reload(hold)

		expirationJob.run()

		val afterSecond = reload(hold)
		assertEquals(HoldStatus.EXPIRED, afterSecond.status)
		assertEquals(afterFirst.expiresAt, afterSecond.expiresAt)
		assertEquals(10, availableSeats(train))
	}

	private fun newTrain(totalSeats: Int): Train =
		trains.save(Train(totalSeats = totalSeats, availableSeats = totalSeats, unitPrice = 50_000))

	private fun createHold(train: Train, userId: String, seats: Int, at: String): Hold {
		clock.now = Instant.parse(at)
		val key = "key-" + UUID.randomUUID()
		return assertIs<HoldCreation.Created>(service.create(userId, train.id!!, seats, key)).hold
	}

	private fun reload(hold: Hold): Hold = holds.findById(hold.id!!).orElseThrow()

	private fun availableSeats(train: Train): Int = trains.findById(train.id!!).orElseThrow().availableSeats
}
