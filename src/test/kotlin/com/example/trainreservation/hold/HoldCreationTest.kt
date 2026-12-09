package com.example.trainreservation.hold

import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClock
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs

// 테스트 메서드의 트랜잭션 롤백에 의존하지 않는다(작업 규칙 6절). 테스트마다 전용 열차와 사용자를 만든다.
// 생성 방식이 조건부 UPDATE 하나만 남았지만 하위 클래스 구조는 그대로 둔다. 구조는 13-4a에서 좌석 방식으로 옮길 때 정한다(13-2).
abstract class HoldCreationTest {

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
	fun `12절 거절 사유, 8절 읽기 단계 2 - 없는 열차로 선점을 요청하면 TRAIN_NOT_FOUND로 거절하고 선점을 만들지 않는다`() {
		// 조건부 UPDATE 방식의 쓰기 트랜잭션은 열차 없음을 판정하지 않는다. 읽기 단계의 판정이 틀리면 외래 키 오류가 그대로 던져진다.
		val missingTrainId = Long.MAX_VALUE

		val result = service.create(user, missingTrainId, seats = 1, requestKey = "k1")

		assertEquals(HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND), result)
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

	@Test
	fun `12절 거절 사유 - 한도 초과와 재고 부족이 함께면 USER_LIMIT_EXCEEDED로 거절한다`() {
		val train = newTrain(totalSeats = 4)
		assertIs<HoldCreation.Created>(service.create(user, train.id!!, seats = 4, requestKey = "k1"))

		// 보유 4석 + 요청 1석은 한도(4석)를 넘고, 잔여 0석은 요청 1석보다 적다.
		val result = service.create(user, train.id!!, seats = 1, requestKey = "k2")

		assertEquals(HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED), result)
		assertEquals(listOf(4), holdsOf(user).map { it.seats })
		assertEquals(0, availableSeats(train))
	}

	// `v1-quantity`의 비관적 락 방식에서는 이 테스트로 "기존 선점 조회를 열차로 좁히는" 변형을 잡지 못했다. 저장이 검사보다 앞이라
	// 좁힌 조회를 지나도 저장에서 고유 제약 위반이 나고, HoldService가 findExisting으로 같은 판정을 냈다.
	// 조건부 UPDATE 방식은 재고 판정이 저장보다 앞서므로 그 변형을 잡는다.
	@Test
	fun `12절 열차 또는 수량이 다른 요청, 거절 사유 - 매진된 다른 열차에 같은 요청 키로 요청하면 요청 키 충돌로 거절한다`() {
		val trainA = newTrain(totalSeats = 10)
		val trainB = newTrain(totalSeats = 1)
		assertIs<HoldCreation.Created>(service.create(user, trainA.id!!, seats = 1, requestKey = "k1"))
		assertIs<HoldCreation.Created>(service.create("user-" + UUID.randomUUID(), trainB.id!!, seats = 1, requestKey = "k1"))

		val result = service.create(user, trainB.id!!, seats = 1, requestKey = "k1")

		assertEquals(HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT), result)
		assertEquals(listOf(trainA.id), holdsOf(user).map { it.trainId })
		assertEquals(9, availableSeats(trainA))
		assertEquals(0, availableSeats(trainB))
	}

	// `v1-quantity`에서 다른 생성 방식의 하위 클래스가 재정의하던 자리다(ADR 0010 T14). 구조는 13-4a에서 정한다.
	protected open fun newTrain(totalSeats: Int): Train =
		trains.save(Train(totalSeats = totalSeats, availableSeats = totalSeats, unitPrice = 50_000))

	protected open fun availableSeats(train: Train): Int = trains.findById(train.id!!).orElseThrow().availableSeats

	private fun holdsOf(userId: String): List<Hold> = holds.findAll().filter { it.userId == userId }
}
