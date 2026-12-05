package com.example.trainreservation.hold

import com.example.trainreservation.RedisTestcontainersConfiguration
import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.testcontainers.containers.GenericContainer
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

// 명세 12절 "Redis 방식의 재고" 가운데 선점 생성의 요청 수준 상황이다(ADR 0010 T9, T11, T15·T16의 생성 부분, 되돌림의 결과).
// Redis 방식에만 있는 경로라 이 방식에만 돌린다(작업 규칙 6절). T15의 잔여 조회 단언은 10-1c2에서 HTTP로 더했다.
// 판매 가능 수량은 Redis의 잔여(R)로 읽는다. 끝에 공용 불변 조건 검사(Redis 방식 식)를 실행한다.
@Import(TestcontainersConfiguration::class, RedisTestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["reservation.hold-creation=redis", "logging.level.org.hibernate.SQL=debug"])
@AutoConfigureMockMvc
class RedisHoldCreationPathTest {

	@Autowired
	lateinit var mvc: MockMvc

	@Autowired
	lateinit var service: HoldService

	@Autowired
	lateinit var creator: RedisHoldCreator

	@Autowired
	lateinit var store: RedisSeatStore

	@Autowired
	lateinit var trains: TrainRepository

	@Autowired
	lateinit var holds: HoldRepository

	@Autowired
	lateinit var redis: StringRedisTemplate

	@Autowired
	lateinit var jdbc: JdbcTemplate

	@Autowired
	lateinit var invariants: InvariantCheck

	// PostgreSQL 컨테이너도 GenericContainer라서 빈 이름으로 고른다.
	@Autowired
	@Qualifier("redisContainer")
	lateinit var container: GenericContainer<*>

	private val fixture by lazy { RedisStockFixture(redis) }

	private val user = "user-" + UUID.randomUUID()

	// 의도적으로 재고 키를 두지 않은 열차. 공용 검사에서 이 열차의 R 검사만 뺀다.
	private var keyless = emptySet<Long>()

	// 뺀 명령. 정리에서 그 명령만 되돌린다.
	private var denied: String? = null

	// DB와 Redis를 같은 범위로 초기화한다(RedisHoldCreationTest와 같은 이유).
	@BeforeEach
	fun resetStores() {
		jdbc.execute(RedisHoldCreationTest.TRUNCATE)
		fixture.reset()
	}

	@AfterEach
	fun cleanUp() {
		restoreAcl()
		invariants.assertAll(keylessTrains = keyless)
	}

	@Test
	fun `12절 Redis 방식의 재고 - 다른 요청 키의 선점으로 R이 0인 상태에서 같은 요청 키를 다시 보내면 확보 없이 기존 선점을 돌려준다(T11)`() {
		val train = newTrain(totalSeats = 4)
		val first = assertIs<HoldCreation.Created>(service.create(user, train.id!!, seats = 2, requestKey = "k1")).hold
		assertIs<HoldCreation.Created>(service.create("user-" + UUID.randomUUID(), train.id!!, seats = 2, requestKey = "k2"))
		assertEquals("0", fixture.stock(train.id!!))

		val result = service.create(user, train.id!!, seats = 2, requestKey = "k1")

		assertEquals(first.id, assertIs<HoldCreation.Existing>(result).hold.id)
		assertEquals("0", fixture.stock(train.id!!))
		assertEquals(1, holdsOf(user).size)
	}

	@Test
	fun `12절 Redis 방식의 재고 - 신뢰 표시가 없으면 재구성 전에는 SEAT_STORE_UNAVAILABLE로 거절하고 재구성 뒤에는 생성한다(T9)`() {
		val train = newTrain(totalSeats = 10)
		fixture.removeValid()

		val before = service.create(user, train.id!!, seats = 2, requestKey = "k1")

		assertEquals(HoldCreation.Rejected(HoldRejection.SEAT_STORE_UNAVAILABLE), before)
		assertEquals(0, holdsOf(user).size)
		assertEquals("10", fixture.stock(train.id!!))

		// 테스트 도우미로 재구성한다. 진행 중인 작업이 없고 선점이 없으므로 R = T − S = 10이다.
		fixture.reset(train.id!! to "10")
		val after = service.create(user, train.id!!, seats = 2, requestKey = "k2")

		assertIs<HoldCreation.Created>(after)
		assertEquals("8", fixture.stock(train.id!!))
	}

	@Test
	fun `12절 Redis 방식의 재고 - 확보 스크립트가 차감 뒤 오류로 멈추면 그 요청과 재구성 전의 선점 요청·잔여 조회를 SEAT_STORE_UNAVAILABLE로 거절한다(T15)`() {
		// 확보의 쓰기 순서(차감 → 기록)에서 기록 명령을 막아 첫 쓰기 뒤에 멈추게 한다(10-1b의 RedisIncompleteRunTest와 같은 방법).
		val train = newTrain(totalSeats = 10)
		deny("hset")

		val first = service.create(user, train.id!!, seats = 3, requestKey = "k1")

		assertEquals(HoldCreation.Rejected(HoldRejection.SEAT_STORE_UNAVAILABLE), first)
		assertEquals(0, holdsOf(user).size)
		assertNull(fixture.valid())
		// 기록 없는 차감이 남는다. 덜 파는 쪽이다(쓰기 순서).
		assertEquals("7", fixture.stock(train.id!!))

		// 권한을 되돌려도 재구성 전까지 선점 요청과 잔여 조회를 받지 않는다.
		restoreAcl()
		val second = service.create(user, train.id!!, seats = 3, requestKey = "k2")

		assertEquals(HoldCreation.Rejected(HoldRejection.SEAT_STORE_UNAVAILABLE), second)
		assertEquals(0, holdsOf(user).size)
		mvc.get("/trains/${train.id}").andExpect {
			status { isServiceUnavailable() }
			content { json("""{"code": "SEAT_STORE_UNAVAILABLE"}""", JsonCompareMode.STRICT) }
		}

		fixture.reset(train.id!! to "10")
		assertIs<HoldCreation.Created>(service.create(user, train.id!!, seats = 3, requestKey = "k3"))
		assertEquals("7", fixture.stock(train.id!!))
		mvc.get("/trains/${train.id}").andExpect {
			status { isOk() }
			content { json("""{"trainId": ${train.id}, "availableSeats": 7}""", JsonCompareMode.STRICT) }
		}
	}

	@Test
	fun `12절 Redis 방식의 재고 - 재고 키가 없는 열차의 선점 요청은 그 요청만 SEAT_STORE_UNAVAILABLE이고 다른 열차는 받는다(T16, 생성)`() {
		val trainA = newTrain(totalSeats = 10)
		// DB에는 있고 재고 키는 없는 열차다(열차를 추가하고 재구성하지 않은 상태).
		val trainB = trains.save(Train(totalSeats = 10, availableSeats = 10, unitPrice = 50_000))
		keyless = setOf(trainB.id!!)

		val onB = service.create(user, trainB.id!!, seats = 2, requestKey = "k1")

		assertEquals(HoldCreation.Rejected(HoldRejection.SEAT_STORE_UNAVAILABLE), onB)
		assertEquals(0, holdsOf(user).size)
		assertNull(fixture.stock(trainB.id!!))
		assertEquals("1", fixture.valid())

		assertIs<HoldCreation.Created>(service.create(user, trainA.id!!, seats = 2, requestKey = "k2"))
		assertEquals("8", fixture.stock(trainA.id!!))
	}

	// 아래 둘은 생성 경로가 롤백 완료 뒤 부르는 되돌림 결과 처리 함수를 직접 부른다(정책 경로).
	// "확보됨 → 실제 DB 롤백 → 기록 없음"의 전체 경로는 재현하지 않는다. 실제 생성 경로에서 롤백 뒤 되돌림으로 이어지는 것은 T5가 본다.
	@Test
	fun `12절 Redis 방식의 재고 - 롤백 완료 뒤의 되돌림이 기록 없음이면 신뢰 표시 삭제를 시도해 재구성 전까지 거절한다`() {
		val train = newTrain(totalSeats = 10)

		creator.undoAfterRollback(UUID.randomUUID())

		assertNull(fixture.valid())
		assertEquals("10", fixture.stock(train.id!!))
		assertEquals(HoldCreation.Rejected(HoldRejection.SEAT_STORE_UNAVAILABLE), service.create(user, train.id!!, seats = 2, requestKey = "k1"))
	}

	@Test
	fun `12절 Redis 방식의 재고 - 롤백 완료 뒤의 되돌림이 이미 되돌림 완료면 정상이고 신뢰 표시가 남는다`() {
		// Lettuce가 재연결 때 다시 보낸 되돌림이 먼저 반영된 경우와 같은 상태를 만든다.
		val train = newTrain(totalSeats = 10)
		val execution = UUID.randomUUID()
		assertEquals(RedisStockResult.Reserved, store.reserve(execution, train.id!!, 3))
		assertEquals(RedisStockResult.Undone, store.undo(execution))

		creator.undoAfterRollback(execution)

		assertEquals("1", fixture.valid())
		assertEquals("10", fixture.stock(train.id!!))
		assertIs<HoldCreation.Created>(service.create(user, train.id!!, seats = 2, requestKey = "k1"))
	}

	private fun newTrain(totalSeats: Int): Train =
		trains.save(Train(totalSeats = totalSeats, availableSeats = totalSeats, unitPrice = 50_000))
			.also { fixture.load(it.id!!, totalSeats) }

	private fun holdsOf(userId: String): List<Hold> = holds.findAll().filter { it.userId == userId }

	private fun deny(command: String) {
		denied = command
		acl("-$command")
	}

	private fun restoreAcl() {
		val command = denied ?: return
		denied = null
		acl("+$command")
	}

	private fun acl(rule: String) {
		val result = container.execInContainer("redis-cli", "ACL", "SETUSER", "default", rule)
		check(result.exitCode == 0 && result.stdout.trim() == "OK") {
			"ACL SETUSER default $rule 실패: exit=${result.exitCode}, stdout=${result.stdout}, stderr=${result.stderr}"
		}
	}
}
