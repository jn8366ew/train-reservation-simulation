package com.example.trainreservation.hold

import com.example.trainreservation.RedisTestcontainersConfiguration
import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.payment.FakeOutcome
import com.example.trainreservation.payment.FakePaymentGateway
import com.example.trainreservation.payment.PaymentAttemptRepository
import com.example.trainreservation.payment.PaymentBegin
import com.example.trainreservation.payment.PaymentOutcome
import com.example.trainreservation.payment.PaymentService
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClock
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import com.example.trainreservation.web.REQUEST_KEY_HEADER
import com.example.trainreservation.web.USER_ID_HEADER
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

// 명세 12절 "Redis 방식의 재고" 가운데 반환과 잔여 조회의 상황이다(ADR 0010 T6, T10, T16의 잔여 조회·반환, 반환의 결과).
// Redis 방식에만 있는 경로라 이 방식에만 돌린다(작업 규칙 6절). 판매 가능 수량은 Redis의 잔여(R)로 읽는다.
// 반환은 전이가 커밋된 뒤에 Redis에 반영한다. 테스트는 서비스 호출이 끝난 뒤(커밋 뒤)에 R을 읽는다.
@Import(TestcontainersConfiguration::class, RedisTestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["reservation.hold-creation=redis", "logging.level.org.hibernate.SQL=debug"])
@AutoConfigureMockMvc
class RedisSeatStockTest {

	@Autowired
	lateinit var mvc: MockMvc

	@Autowired
	lateinit var service: HoldService

	@Autowired
	lateinit var expiration: ExpirationJob

	@Autowired
	lateinit var payments: PaymentService

	@Autowired
	lateinit var fake: FakePaymentGateway

	@Autowired
	lateinit var seatStock: RedisSeatStock

	@Autowired
	lateinit var store: RedisSeatStore

	@Autowired
	lateinit var trains: TrainRepository

	@Autowired
	lateinit var holds: HoldRepository

	@Autowired
	lateinit var attempts: PaymentAttemptRepository

	@Autowired
	lateinit var clock: TestClock

	@Autowired
	lateinit var redis: StringRedisTemplate

	@Autowired
	lateinit var jdbc: JdbcTemplate

	@Autowired
	lateinit var invariants: InvariantCheck

	private val fixture by lazy { RedisStockFixture(redis) }

	private val user = "user-" + UUID.randomUUID()

	// 의도적으로 재고 키를 없앤 열차. 공용 검사에서 이 열차의 R 검사만 뺀다.
	private var keyless = emptySet<Long>()

	// DB와 Redis를 같은 범위로 초기화한다(RedisHoldCreationTest와 같은 이유).
	@BeforeEach
	fun resetStores() {
		jdbc.execute(RedisHoldCreationTest.TRUNCATE)
		fixture.reset()
		clock.now = Instant.parse("2026-12-01T10:00:00Z")
	}

	@AfterEach
	fun cleanUp() {
		fake.nextOutcome = FakeOutcome.APPROVE
		invariants.assertAll(keylessTrains = keyless)
	}

	@Test
	fun `12절 Redis 방식의 재고 - 취소된 선점을 다시 취소하면 R이 바뀌지 않고 재구성 뒤에 다시 취소해도 바뀌지 않는다(T6 취소)`() {
		val train = newTrain(totalSeats = 10)
		val hold = createHold(train, seats = 2)
		assertEquals("8", fixture.stock(train.id!!))

		assertIs<HoldCancellation.Cancelled>(service.cancel(user, hold.id!!))
		assertEquals("10", fixture.stock(train.id!!))
		assertIs<HoldCancellation.Unchanged>(service.cancel(user, hold.id!!))
		assertEquals("10", fixture.stock(train.id!!))

		// 진행 중인 작업이 없는 상태에서 테스트 도우미로 재구성한다. 기록 키와 반환 표시를 모두 지우고 R = T − S(= 10 − 0)를 넣는다.
		// 반환 표시가 없어져도 상태 변경 없는 처리가 반환을 부르지 않는 것을 본다(ADR 0010 R4 "재구성한 값에는 그 반환이 이미 들어 있다").
		fixture.reset(train.id!! to "10")
		assertNull(fixture.released(hold.id!!))

		assertIs<HoldCancellation.Unchanged>(service.cancel(user, hold.id!!))

		assertEquals("10", fixture.stock(train.id!!))
		assertEquals(HoldStatus.CANCELLED, holds.findById(hold.id!!).orElseThrow().status)
	}

	@Test
	fun `12절 Redis 방식의 재고 - 만료 작업을 두 번 실행하면 R은 첫 번째에만 늘어난다(T6 만료)`() {
		val train = newTrain(totalSeats = 10)
		val hold = createHold(train, seats = 2)
		clock.now = Instant.parse("2026-12-01T10:06:00Z")

		assertEquals(1, expiration.run())
		assertEquals("10", fixture.stock(train.id!!))
		assertEquals(0, expiration.run())

		assertEquals("10", fixture.stock(train.id!!))
		assertEquals(HoldStatus.EXPIRED, holds.findById(hold.id!!).orElseThrow().status)
	}

	@Test
	fun `H7 12절 Redis 방식의 재고 - 만료 후 확정 실패를 반영하면 커밋 뒤 R이 한 번 늘고 같은 결과를 다시 반영해도 바뀌지 않는다(T6 결과 반영)`() {
		val train = newTrain(totalSeats = 10)
		val hold = createHold(train, seats = 2)
		clock.now = Instant.parse("2026-12-01T10:01:00Z")
		val started = assertIs<PaymentBegin.Started>(payments.begin(user, hold.id!!, "pay-1"))
		fake.nextOutcome = FakeOutcome.DECLINE
		val response = payments.requestPg(started)
		clock.now = Instant.parse("2026-12-01T10:06:00Z")
		assertEquals("8", fixture.stock(train.id!!))

		assertEquals(PaymentOutcome.Failed, payments.applyResult(started, response))

		assertEquals(HoldStatus.EXPIRED, holds.findById(hold.id!!).orElseThrow().status)
		assertEquals(PaymentAttemptStatus.FAILED, attempts.findById(started.attemptId).orElseThrow().status)
		assertEquals("10", fixture.stock(train.id!!))

		// 만료로 끝난 선점에 같은 결과가 늦게 다시 온다. 상태 변경 없는 처리라 반환을 부르지 않는다.
		payments.applyResult(started, response)

		assertEquals("10", fixture.stock(train.id!!))
	}

	@Test
	fun `2절 12절 Redis 방식의 재고 - available_seats가 0이어도 생성하고 잔여 조회는 R이며 취소 뒤에도 available_seats는 0이다(T10)`() {
		val train = newTrain(totalSeats = 10)
		jdbc.update("update train set available_seats = 0 where id = ?", train.id!!)

		mvc.post("/trains/${train.id}/holds") {
			header(USER_ID_HEADER, user)
			header(REQUEST_KEY_HEADER, "k1")
			contentType = MediaType.APPLICATION_JSON
			content = """{"seats": 3}"""
		}.andExpect { status { isCreated() } }
		mvc.get("/trains/${train.id}").andExpect {
			status { isOk() }
			content { json("""{"trainId": ${train.id}, "availableSeats": 7}""", JsonCompareMode.STRICT) }
		}
		val holdId = holds.findByUserIdAndRequestKey(user, "k1")!!.id!!
		mvc.post("/holds/$holdId/cancel") { header(USER_ID_HEADER, user) }.andExpect { status { isOk() } }
		mvc.get("/trains/${train.id}").andExpect {
			status { isOk() }
			content { json("""{"trainId": ${train.id}, "availableSeats": 10}""", JsonCompareMode.STRICT) }
		}

		assertEquals(0, trains.findById(train.id!!).orElseThrow().availableSeats)
	}

	@Test
	fun `12절 Redis 방식의 재고 - 재고 키가 없는 열차의 잔여 조회는 그 요청만 SEAT_STORE_UNAVAILABLE이고 반환은 키를 만들지 않으며 취소의 응답이다(T16 잔여 조회·반환)`() {
		val trainA = newTrain(totalSeats = 10)
		val trainB = newTrain(totalSeats = 10)
		val hold = createHold(trainB, seats = 2)
		// 키가 있을 때 만든 선점의 열차에서 재고 키를 지운다(열차 구성을 바꾸고 재구성하지 않은 상태).
		fixture.removeStock(trainB.id!!)
		keyless = setOf(trainB.id!!)

		mvc.get("/trains/${trainB.id}").andExpect {
			status { isServiceUnavailable() }
			content { json("""{"code": "SEAT_STORE_UNAVAILABLE"}""", JsonCompareMode.STRICT) }
		}
		mvc.get("/trains/${trainA.id}").andExpect { status { isOk() } }

		mvc.post("/holds/${hold.id}/cancel") { header(USER_ID_HEADER, user) }.andExpect {
			status { isOk() }
			jsonPath("$.status") { value("CANCELLED") }
		}

		assertEquals(HoldStatus.CANCELLED, holds.findById(hold.id!!).orElseThrow().status)
		assertNull(fixture.stock(trainB.id!!))
		assertEquals("1", fixture.valid())
		assertIs<HoldCreation.Created>(service.create(user, trainA.id!!, seats = 2, requestKey = "k2"))
		assertEquals("8", fixture.stock(trainA.id!!))
	}

	// 반환 콜백이 커밋 뒤 부르는 반환 결과 처리 함수를 직접 부른다(되돌림 정책 테스트와 같은 방식).
	@Test
	fun `12절 Redis 방식의 재고 - 커밋 뒤의 반환이 이미 반환됨이면 정상이고 신뢰 표시가 남는다`() {
		// Lettuce가 재연결 때 다시 보낸 반환이 먼저 반영된 경우와 같은 상태를 만든다.
		val train = newTrain(totalSeats = 10)
		val hold = createHold(train, seats = 2)
		assertIs<HoldCancellation.Cancelled>(service.cancel(user, hold.id!!))
		assertEquals("10", fixture.stock(train.id!!))
		assertEquals(RedisStockResult.AlreadyReleased, store.release(hold.id!!, train.id!!, 2))

		seatStock.releaseAfterCommit(hold.id!!, train.id!!, 2)

		assertEquals("1", fixture.valid())
		assertEquals("10", fixture.stock(train.id!!))
	}

	private fun newTrain(totalSeats: Int): Train =
		trains.save(Train(totalSeats = totalSeats, availableSeats = totalSeats, unitPrice = 50_000))
			.also { fixture.load(it.id!!, totalSeats) }

	private fun createHold(train: Train, seats: Int): Hold =
		assertIs<HoldCreation.Created>(service.create(user, train.id!!, seats, "key-" + UUID.randomUUID())).hold
}
