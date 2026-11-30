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

// 테스트 메서드의 트랜잭션 롤백에 의존하지 않는다(작업 규칙 6절). 테스트마다 전용 열차와 사용자를 만든다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class HoldCreationTest {

	@Autowired
	lateinit var service: HoldService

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
	fun `H1 선점 생성 - 재고를 차감하고 만료 시각을 정한다`() {
		val train = newTrain(totalSeats = 10)
		clock.now = Instant.parse("2026-12-01T10:00:00Z")

		val result = service.create(user, train.id!!, seats = 2, requestKey = "k1")

		val hold = assertIs<HoldCreation.Created>(result).hold
		assertEquals(HoldStatus.ACTIVE, hold.status)
		assertEquals(Instant.parse("2026-12-01T10:05:00Z"), hold.expiresAt)
		assertEquals(8, availableSeats(train))
	}

	@Test
	fun `H1 조건 불충족 - 수량이 양의 정수가 아니면 거절한다`() {
		val train = newTrain(totalSeats = 10)

		val result = service.create(user, train.id!!, seats = 0, requestKey = "k1")

		assertEquals(HoldCreation.Rejected(HoldRejection.INVALID_SEATS), result)
		assertEquals(10, availableSeats(train))
		assertEquals(0, holdsOf(user).size)
	}

	@Test
	fun `H1 조건 불충족, 12절 부분 판매 없음 - 판매 가능 수량이 부족하면 거절한다`() {
		val train = newTrain(totalSeats = 2)

		val result = service.create(user, train.id!!, seats = 3, requestKey = "k1")

		assertEquals(HoldCreation.Rejected(HoldRejection.NOT_ENOUGH_SEATS), result)
		assertEquals(2, availableSeats(train))
		assertEquals(0, holdsOf(user).size)
	}

	@Test
	fun `H1 조건 불충족, I2 - 사용자 한도를 넘으면 거절한다`() {
		val train = newTrain(totalSeats = 10)
		assertIs<HoldCreation.Created>(service.create(user, train.id!!, seats = 3, requestKey = "k1"))

		val result = service.create(user, train.id!!, seats = 2, requestKey = "k2")

		assertEquals(HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED), result)
		assertEquals(3, holdsOf(user).sumOf { it.seats })
		assertEquals(7, availableSeats(train))
	}

	@Test
	fun `12절 같은 요청 키로 선점 요청을 다시 보낸다 - 선점은 한 건이고 재고는 한 번만 차감된다`() {
		val train = newTrain(totalSeats = 10)
		val first = assertIs<HoldCreation.Created>(service.create(user, train.id!!, seats = 2, requestKey = "k1")).hold

		val second = service.create(user, train.id!!, seats = 2, requestKey = "k1")

		assertEquals(first.id, assertIs<HoldCreation.Existing>(second).hold.id)
		assertEquals(1, holdsOf(user).size)
		assertEquals(8, availableSeats(train))
	}

	@Test
	fun `12절 같은 요청 키에 내용이 다른 요청이 온다 - 거절한다`() {
		val train = newTrain(totalSeats = 10)
		assertIs<HoldCreation.Created>(service.create(user, train.id!!, seats = 2, requestKey = "k1"))

		val result = service.create(user, train.id!!, seats = 3, requestKey = "k1")

		assertEquals(HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT), result)
		assertEquals(listOf(2), holdsOf(user).map { it.seats })
		assertEquals(8, availableSeats(train))
	}

	private fun newTrain(totalSeats: Int): Train =
		trains.save(Train(totalSeats = totalSeats, availableSeats = totalSeats, unitPrice = 50_000))

	private fun availableSeats(train: Train): Int = trains.findById(train.id!!).orElseThrow().availableSeats

	private fun holdsOf(userId: String): List<Hold> = holds.findAll().filter { it.userId == userId }
}
