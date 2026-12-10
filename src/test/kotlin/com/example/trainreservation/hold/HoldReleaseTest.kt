package com.example.trainreservation.hold

import com.example.trainreservation.TestcontainersConfiguration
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
	lateinit var seatStock: SeatStock

	@Autowired
	lateinit var seatNumbers: HoldSeatNumbers

	@Autowired
	lateinit var jdbc: JdbcTemplate

	@Autowired
	lateinit var clock: TestClock

	@Autowired
	lateinit var invariants: InvariantCheck

	private val user = "user-" + UUID.randomUUID()

	@AfterEach
	fun checkInvariants() = invariants.assertAll()

	@Test
	fun `H4 취소 - 선점을 취소하고 좌석을 반환한다`() {
		val train = newTrain()
		val hold = createHold(train, user, listOf("A1", "A2"), at = "2026-12-01T10:00:00Z")

		val result = service.cancel(user, hold.id!!)

		assertIs<HoldCancellation.Cancelled>(result)
		assertEquals(HoldStatus.CANCELLED, reload(hold).status)
		assertEquals(10, availableSeats(train))
	}

	@Test
	fun `4절 허용하지 않는 것 - 소유자가 아닌 사용자의 취소는 거절한다`() {
		val train = newTrain()
		val hold = createHold(train, user, listOf("A1", "A2"), at = "2026-12-01T10:00:00Z")
		val other = "user-" + UUID.randomUUID()

		val result = service.cancel(other, hold.id!!)

		assertEquals(HoldCancellation.Rejected(CancelRejection.NOT_OWNER), result)
		assertEquals(HoldStatus.ACTIVE, reload(hold).status)
		assertEquals(8, availableSeats(train))
	}

	@Test
	fun `H3 만료 작업 - 판정 시각이 만료 시각과 같은 선점부터 만료한다`() {
		val train = newTrain()
		val expiring = createHold(train, user, listOf("A1", "A2"), at = "2026-12-01T10:00:00Z")
		val remaining = createHold(train, user, listOf("A3", "A4"), at = "2026-12-01T10:01:00Z")
		clock.now = Instant.parse("2026-12-01T10:05:00Z")

		expirationJob.run()

		assertEquals(HoldStatus.EXPIRED, reload(expiring).status)
		assertEquals(HoldStatus.ACTIVE, reload(remaining).status)
		assertEquals(8, availableSeats(train))
	}

	@Test
	fun `12절 만료 처리가 중복 실행된다 - 두 번째 실행은 효과가 없다`() {
		val train = newTrain()
		val hold = createHold(train, user, listOf("A1", "A2"), at = "2026-12-01T10:00:00Z")
		clock.now = Instant.parse("2026-12-01T10:05:00Z")
		expirationJob.run()
		val afterFirst = reload(hold)

		expirationJob.run()

		val afterSecond = reload(hold)
		assertEquals(HoldStatus.EXPIRED, afterSecond.status)
		assertEquals(afterFirst.expiresAt, afterSecond.expiresAt)
		assertEquals(10, availableSeats(train))
	}

	@Test
	fun `12절 반환 뒤 이력, I7 - 취소한 선점에 반환을 다시 실행해도 새 주인의 좌석은 활성이고 원래 좌석은 이력으로 남는다`() {
		val train = newTrain()
		val first = "user-" + UUID.randomUUID()
		val second = "user-" + UUID.randomUUID()
		clock.now = Instant.parse("2026-12-01T10:00:00Z")
		val firstHold = assertIs<HoldCreation.Created>(service.create(first, train.id!!, listOf("A1"), "first-key")).hold
		assertIs<HoldCancellation.Cancelled>(service.cancel(first, firstHold.id!!))
		val secondHold = assertIs<HoldCreation.Created>(service.create(second, train.id!!, listOf("A1"), "second-key")).hold

		// 취소된 선점을 다시 취소하면 전이가 NoChange라 반환에 닿지 않는다. 그래서 반환을 직접 부른다.
		seatStock.release(reload(firstHold))

		// 잔여 수가 우연히 맞아도 잘못된 반환을 잡도록 연결 행의 존재와 활성 여부를 직접 읽는다.
		val expectedLinks = listOf(Link(firstHold.id!!, active = false), Link(secondHold.id!!, active = true))
		assertEquals(expectedLinks, linksOfA1(train))
		assertEquals(listOf("A1"), seatNumbers.of(firstHold.id!!).map { it.toString() })
		assertEquals(9, availableSeats(train))

		// 원래 요청 키의 재전송은 보존된 이력을 읽어 기존 CANCELLED 선점을 돌려준다. 새 주인의 연결은 그대로다.
		val resent = assertIs<HoldCreation.Existing>(service.create(first, train.id!!, listOf("A1"), "first-key"))
		assertEquals(firstHold.id, resent.hold.id)
		assertEquals(HoldStatus.CANCELLED, resent.hold.status)
		assertEquals(listOf("A1"), resent.seats.map { it.toString() })
		assertEquals(expectedLinks, linksOfA1(train))
	}

	private fun newTrain(): Train = saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS.take(10), unitPrice = 30_000, firstClassUnitPrice = 50_000)

	private fun createHold(train: Train, userId: String, seats: List<String>, at: String): Hold {
		clock.now = Instant.parse(at)
		val key = "key-" + UUID.randomUUID()
		return assertIs<HoldCreation.Created>(service.create(userId, train.id!!, seats, key)).hold
	}

	private fun reload(hold: Hold): Hold = holds.findById(hold.id!!).orElseThrow()

	private fun availableSeats(train: Train): Int = seatStock.available(train.id!!)!!

	data class Link(val holdId: Long, val active: Boolean)

	private fun linksOfA1(train: Train): List<Link> =
		jdbc.query(
			"""
			select hs.hold_id, hs.active from hold_seat hs join seat s on s.id = hs.seat_id
			where s.train_id = ? and s.car = 'A' and s.no = 1 order by hs.hold_id
			""".trimIndent(),
			{ row, _ -> Link(row.getLong("hold_id"), row.getBoolean("active")) },
			train.id!!,
		)
}
