package com.example.trainreservation.hold

import com.example.trainreservation.RedisTestcontainersConfiguration
import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClock
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import com.example.trainreservation.web.REQUEST_KEY_HEADER
import com.example.trainreservation.web.USER_ID_HEADER
import io.lettuce.core.RedisCommandTimeoutException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.testcontainers.containers.GenericContainer
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

// 명세 12절 "Redis 방식의 재고" 가운데 Redis 일시 정지로 응답 없음이다(ADR 0010 T8). Redis 방식에만 있는 경로라 이 방식에만 돌린다(작업 규칙 6절).
// 작업 규칙 6절의 한정된 예외: 실제 시간을 기다리고, 설정 미적용을 검출하려고 요청마다 완료 상한(고정 10초)을 단언한다.
// 상한은 검사 대상인 설정값에서 계산하지 않는다. Lettuce 기본값 60초가 적용된 상태를 잡는 값이고, 정확히 1초가 적용됐다는 근거는 10-1b의 설정값 확인이다.
// 연결과 정상 호출이 성립한 뒤에 정지한다. 연결이 끊긴 것을 이미 감지해 바로 거절하는 경우는 대상이 아니다(원인이 명령 시간 초과인지 본다).
// 늦게 실행될 수 있는 확보 때문에 R의 정확한 값은 단언하지 않는다. 정지를 푼 뒤의 R과 실행 기록은 관측값으로만 남긴다.
@Import(TestcontainersConfiguration::class, RedisTestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["reservation.hold-creation=redis", "logging.level.org.hibernate.SQL=debug"])
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension::class)
class RedisPauseTest {

	@Autowired
	lateinit var mvc: MockMvc

	@Autowired
	lateinit var trains: TrainRepository

	@Autowired
	lateinit var holds: HoldRepository

	@Autowired
	lateinit var redis: StringRedisTemplate

	@Autowired
	lateinit var jdbc: JdbcTemplate

	@Autowired
	lateinit var clock: TestClock

	@Autowired
	lateinit var invariants: InvariantCheck

	// PostgreSQL 컨테이너도 GenericContainer라서 빈 이름으로 고른다.
	@Autowired
	@Qualifier("redisContainer")
	lateinit var container: GenericContainer<*>

	private val fixture by lazy { RedisStockFixture(redis) }

	@BeforeEach
	fun resetStores() {
		jdbc.execute(RedisHoldCreationTest.TRUNCATE)
		fixture.reset()
		clock.now = Instant.parse("2026-12-01T10:00:00Z")
	}

	// 테스트 안에서 정지를 풀고 워커를 회수한 뒤에 돈다. 검사가 실패해도 데이터를 초기화한다.
	@AfterEach
	fun cleanUp() {
		try {
			invariants.assertAll()
		} finally {
			jdbc.execute(RedisHoldCreationTest.TRUNCATE)
			fixture.reset()
		}
	}

	@Test
	fun `12절 Redis 방식의 재고 - Redis를 일시 정지하면 선점 요청과 잔여 조회가 명령 시간 초과로 SEAT_STORE_UNAVAILABLE이고 풀린 뒤에는 받는다(T8)`(output: CapturedOutput) {
		val train = trains.save(Train(totalSeats = 10, availableSeats = 10, unitPrice = 50_000)).also { fixture.load(it.id!!, 10) }
		// 연결과 정상 호출이 성립한 상태를 먼저 만든다.
		assertEquals(201, postHold(train.id!!, "u1-" + UUID.randomUUID(), "k1").response.status)

		val pausedUser = "u2-" + UUID.randomUUID()
		val worker = Executors.newSingleThreadExecutor()
		// 컨테이너를 만든 Testcontainers의 Docker 클라이언트로 그 컨테이너만 정지·재개한다. 정리 명령과 볼륨은 쓰지 않는다.
		container.dockerClient.pauseContainerCmd(container.containerId).exec()
		try {
			val beforePost = output.all.length
			val post = bounded(worker, "선점 요청") { postHold(train.id!!, pausedUser, PAUSED_KEY) }
			assertEquals(503, post.response.status)
			assertEquals("""{"code":"SEAT_STORE_UNAVAILABLE"}""", post.response.contentAsString)
			// ⓐ 생성의 근거: 결과 불명 경고의 원인이 명령 시간 초과다(끊김 감지로 바로 거절한 경로가 아니다).
			assertTrue(RedisCommandTimeoutException::class.java.name in output.all.substring(beforePost), "선점 요청의 경고에 명령 시간 초과가 없다")

			val get = bounded(worker, "잔여 조회") { mvc.get("/trains/${train.id}").andReturn() }
			assertEquals(503, get.response.status)
			assertEquals("""{"code":"SEAT_STORE_UNAVAILABLE"}""", get.response.contentAsString)
			// 조회의 근거는 따로 본다: 처리된 예외의 원인 사슬에 명령 시간 초과가 있다.
			assertTrue(causes(get.resolvedException).any { it is RedisCommandTimeoutException }, "잔여 조회의 원인에 명령 시간 초과가 없다: ${get.resolvedException}")
			log.info("T8 관측: 정지 중 재연결 로그 {}건", output.all.substring(beforePost).lines().count { "Reconnect" in it })
		} finally {
			container.dockerClient.unpauseContainerCmd(container.containerId).exec()
			// 남은 요청을 회수한다. 정지를 푼 뒤라 늦어도 끝난다.
			worker.shutdown()
			check(worker.awaitTermination(WORKER_DRAIN.toSeconds(), TimeUnit.SECONDS)) { "워커가 끝나지 않았다" }
		}

		// 별도 연결의 응답은 애플리케이션 연결의 이전 명령이 끝났다는 뜻이 아니다. 서버가 돌아왔는지만 본다.
		val ping = container.execInContainer("redis-cli", "PING")
		assertEquals("PONG", ping.stdout.trim())
		assertEquals(201, postHold(train.id!!, "u3-" + UUID.randomUUID(), "k3").response.status)

		assertEquals(null, holds.findByUserIdAndRequestKey(pausedUser, PAUSED_KEY))
		assertEquals("1", fixture.valid())
		assertEquals(10, trains.findById(train.id!!).orElseThrow().availableSeats)
		// 관측값이다. 단언하지 않는다. 보이지 않았다고 늦게 실행될 수 없다고 결론 내리지 않는다.
		log.info("T8 관측: 정지를 푼 뒤 R={}, 실행 기록={}", fixture.stock(train.id!!), fixture.executions())
	}

	// 요청 하나를 워커에서 돌리고 완료 상한 안에 끝나는지 본다. 넘기면 실패하고, 요청은 정리에서 회수한다.
	private fun bounded(worker: ExecutorService, name: String, request: () -> MvcResult): MvcResult {
		val started = System.nanoTime()
		val future = worker.submit<MvcResult> { request() }
		val result = try {
			future.get(COMPLETION_BOUND.toSeconds(), TimeUnit.SECONDS)
		} catch (e: TimeoutException) {
			fail("$name 이 완료 상한 ${COMPLETION_BOUND.toSeconds()}초 안에 끝나지 않았다")
		}
		log.info("T8 관측: {} 걸린 시간 {}ms", name, Duration.ofNanos(System.nanoTime() - started).toMillis())
		return result
	}

	private fun postHold(trainId: Long, userId: String, requestKey: String): MvcResult =
		mvc.post("/trains/$trainId/holds") {
			header(USER_ID_HEADER, userId)
			header(REQUEST_KEY_HEADER, requestKey)
			contentType = MediaType.APPLICATION_JSON
			content = """{"seats": 2}"""
		}.andReturn()

	private fun causes(e: Throwable?): Sequence<Throwable> = generateSequence(e) { it.cause }

	private companion object {
		private val log = LoggerFactory.getLogger(RedisPauseTest::class.java)
		const val PAUSED_KEY = "k-timeout"
		// 고정값이다. Lettuce 기본값 60초가 적용되면 확실히 넘고, 적용된 1초에 DB 조회·MockMvc·Windows Docker의 정지 지연을 더해도 여유가 크다.
		val COMPLETION_BOUND: Duration = Duration.ofSeconds(10)
		val WORKER_DRAIN: Duration = Duration.ofSeconds(90)
	}
}
