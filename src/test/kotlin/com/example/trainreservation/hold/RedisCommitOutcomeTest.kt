package com.example.trainreservation.hold

import com.example.trainreservation.RedisTestcontainersConfiguration
import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.payment.RecoveryScheduler
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.LockWaitObserver
import com.example.trainreservation.support.TestClock
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.support.backendPid
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import com.example.trainreservation.web.REQUEST_KEY_HEADER
import com.example.trainreservation.web.USER_ID_HEADER
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.client.RestClient
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// 명세 12절 "Redis 방식의 재고" 가운데 락 대기를 확인하며 순서를 통제하는 셋이다(ADR 0010 T1, T13, T7).
// Redis 방식에만 있는 경로(확보 뒤의 쓰기 트랜잭션, 커밋 뒤의 반환)라 이 방식에만 돌린다(작업 규칙 6절).
//
// 장애 주입: 커밋 결과 불명(T1, T7)은 테스트 DB에만 만든 지연 제약 트리거로 COMMIT을 테스트의 권고 락에서 기다리게 한 뒤 그 연결을 종료한다.
// 롤백 자체 실패(T13)는 쓰기 트랜잭션의 권고 락을 테스트가 먼저 쥐고, 기다리는 연결을 종료한다. 운영 스키마와 마이그레이션은 바꾸지 않는다.
// 트리거와 함수는 락과 워커를 먼저 정리한 뒤 지운다. 기다리는 트랜잭션이 남아 있으면 DROP이 그 뒤에서 기다리기 때문이다.
//
// T1만 실제 HTTP 포트로 부른다. MockMvc는 처리되지 않은 예외를 500 응답으로 바꾸지 않고 다시 던지기 때문이다(16절 500의 확인).
// 완료 기록(beforeCommit, afterCompletion의 원래 상태, 분류)은 운영 코드의 관측 로그에서 읽고, 단언은 상태 값에만 건다.
//
// 전제와 한계: 이 구간에 테스트가 띄운 호출은 하나뿐이고 테스트는 JVM 하나에서 차례로 돈다. 기다리는 연결이 워커의 호출이라는 것은 소거로 판단한다.
@Import(TestcontainersConfiguration::class, RedisTestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(
	webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
	properties = [
		"reservation.hold-creation=redis",
		"logging.level.org.hibernate.SQL=debug",
		"logging.level.com.example.trainreservation.hold.WriteCompletion=debug",
		"logging.level.com.example.trainreservation.hold.RedisHoldCreator=debug",
	],
)
@ExtendWith(OutputCaptureExtension::class)
class RedisCommitOutcomeTest {

	@LocalServerPort
	var port: Int = 0

	@Autowired
	lateinit var service: HoldService

	@Autowired
	lateinit var trains: TrainRepository

	@Autowired
	lateinit var holds: HoldRepository

	@Autowired
	lateinit var dataSource: DataSource

	@Autowired
	lateinit var jdbc: JdbcTemplate

	@Autowired
	lateinit var redis: StringRedisTemplate

	@Autowired
	lateinit var clock: TestClock

	@Autowired
	lateinit var context: ApplicationContext

	@Autowired
	lateinit var invariants: InvariantCheck

	private val fixture by lazy { RedisStockFixture(redis) }

	private val user = "user-" + UUID.randomUUID()

	@BeforeEach
	fun resetStores() {
		// 만료·복구 작업이 돌면 소거가 깨진다. 꺼져 있지 않으면 바로 실패한다.
		assertTrue(context.getBeanNamesForType(ExpirationScheduler::class.java).isEmpty(), "만료 작업이 켜져 있다")
		assertTrue(context.getBeanNamesForType(RecoveryScheduler::class.java).isEmpty(), "복구 작업이 켜져 있다")
		dropTrigger()
		jdbc.execute(RedisHoldCreationTest.TRUNCATE)
		fixture.reset()
		clock.now = Instant.parse("2026-12-01T10:00:00Z")
	}

	// 테스트 안의 정리가 끝난 뒤의 보조 정리다. 이것만으로 정리가 끝났다고 보지 않는다.
	@AfterEach
	fun cleanUp() {
		dropTrigger()
		invariants.assertAll()
	}

	@Test
	fun `12절 Redis 방식의 재고 - 생성 트랜잭션의 COMMIT을 기다리는 연결을 종료하면 500이고 확보를 유지하며 되돌리지 않는다(T1)`(output: CapturedOutput) {
		val train = newTrain(totalSeats = 10)
		installTrigger("after insert on hold", "new.request_key = '$T1_KEY'")

		val outcome = blockAndTerminate(COMMIT_PHRASE, holdKey = { holder -> lockCommitKey(holder) }) { worker ->
			worker.submit<Int> { postHold(train.id!!, seats = 3) }
		}

		// ⓑ 확보가 쓰기보다 먼저다. 관측 시점에 이미 차감돼 있다.
		assertEquals("7", outcome.stockAtObservation)
		assertEquals(500, outcome.result.get())
		// 실제로 롤백된 사례다. 보수적 분류로 확보를 유지한다: R = T − n, S = 0, Δ = T − S − R = n.
		assertEquals("7", fixture.stock(train.id!!))
		assertEquals(0, holdsOf(user).size)
		assertEquals(3, 10 - 0 - fixture.stock(train.id!!)!!.toInt())
		assertEquals(listOf("RESERVED"), fixture.executions().values.toList())
		assertEquals("1", fixture.valid())
		// ⓒ 커밋 단계에 들어갔고(beforeCommit) 롤백 완료가 통지됐어도 결과 불명이다. 롤백 완료가 아닌 원래 상태면 이 장치는 의도한 경로가 아니다.
		val record = completionRecord(output)
		assertTrue("beforeCommit=true" in record, record)
		assertTrue("afterCompletion=STATUS_ROLLED_BACK" in record, record)
		assertTrue("outcome=UNKNOWN" in record, record)
	}

	@Test
	fun `12절 Redis 방식의 재고 - 쓰기 트랜잭션이 권고 락에서 기다리다 연결이 종료되어 롤백 자체가 실패하면 결과 불명이고 되돌리지 않는다(T13)`(output: CapturedOutput) {
		val train = newTrain(totalSeats = 10)

		val outcome = blockAndTerminate(USER_TRAIN_LOCK_PHRASE, holdKey = { holder -> lockUserTrain(holder, train.id!!) }) { worker ->
			worker.submit<HoldCreation> { service.create(user, train.id!!, seats = 3, requestKey = "k13") }
		}

		assertEquals("7", outcome.stockAtObservation)
		val failure = assertIs<ExecutionException>(runCatching { outcome.result.get() }.exceptionOrNull())
		val unknown = assertIs<HoldCreationOutcomeUnknownException>(failure.cause)
		assertNotNull(unknown.cause, "원래 예외(롤백 실패)를 원인으로 보존해야 한다")
		assertEquals("7", fixture.stock(train.id!!))
		assertEquals(0, holdsOf(user).size)
		assertEquals(listOf("RESERVED"), fixture.executions().values.toList())
		assertEquals("1", fixture.valid())
		// ⓒ 커밋 단계에 들어가지 않았고 실제 완료 통지가 STATUS_UNKNOWN이다(통지 없음과 구분한다).
		val record = completionRecord(output)
		assertTrue("beforeCommit=false" in record, record)
		assertTrue("afterCompletion=STATUS_UNKNOWN" in record, record)
		assertTrue("outcome=UNKNOWN" in record, record)
	}

	@Test
	fun `12절 Redis 방식의 재고 - 취소 트랜잭션의 COMMIT을 기다리는 연결을 종료하면 선점은 ACTIVE이고 반환하지 않는다(T7)`() {
		val train = newTrain(totalSeats = 10)
		val hold = assertIs<HoldCreation.Created>(service.create(user, train.id!!, seats = 2, requestKey = "k7")).hold
		assertEquals("8", fixture.stock(train.id!!))
		// 그 선점을 CANCELLED로 바꾸는 UPDATE에서만 걸린다. 반환을 등록하는 RELEASE 가지를 지난 트랜잭션이다.
		installTrigger("after update on hold", "new.id = ${hold.id!!} and new.status = 'CANCELLED'")

		val outcome = blockAndTerminate(COMMIT_PHRASE, holdKey = { holder -> lockCommitKey(holder) }) { worker ->
			worker.submit<HoldCancellation> { service.cancel(user, hold.id!!) }
		}

		assertIs<ExecutionException>(runCatching { outcome.result.get() }.exceptionOrNull())
		assertEquals(HoldStatus.ACTIVE, holds.findById(hold.id!!).orElseThrow().status)
		// R과 반환 표시에서 반환의 효과가 없음을 본다. 콜백이 불리지 않았다는 판단은 경로와 로그 기록으로 따로 한다.
		assertEquals("8", fixture.stock(train.id!!))
		assertNull(fixture.released(hold.id!!))
		assertEquals("1", fixture.valid())
	}

	private class Blocked<T>(val result: Future<T>, val stockAtObservation: String?)

	// 테스트 연결이 락을 쥔 채 워커를 띄우고, 기다리는 연결이 정확히 하나 보이면 그 연결을 종료하고 사라진 것을 확인한다.
	// 정리 순서: 락(테스트 트랜잭션 롤백) → 워커 회수. 트리거는 이 함수가 끝난 뒤 지운다. 실패 경로에서도 같다.
	private fun <T> blockAndTerminate(
		phrase: String,
		holdKey: (Connection) -> Unit,
		start: (ExecutorService) -> Future<T>,
	): Blocked<T> {
		val worker = Executors.newSingleThreadExecutor()
		try {
			dataSource.connection.use { holder ->
				LockWaitObserver(dataSource).use { observer ->
					holder.autoCommit = false
					try {
						holdKey(holder)
						val holderPid = backendPid(holder)
						assertEquals(0, observer.candidates(holderPid, phrase), "워커를 띄우기 전인데 후보가 있다")
						val result = start(worker)
						val pid = observer.awaitExactlyOne(holderPid, phrase, OBSERVE_TIMEOUT)
						val stock = redis.keys(RedisSeatStore.STOCK_KEY_PREFIX + "*").single().let { redis.opsForValue().get(it) }
						observer.terminate(pid)
						observer.awaitGone(pid, OBSERVE_TIMEOUT)
						holder.rollback()
						// 결과를 기다려 워커가 끝난 뒤에 단언하게 한다. 예외는 호출한 쪽이 Future에서 다시 꺼낸다.
						runCatching { result.get(WORKER_TIMEOUT.toSeconds(), TimeUnit.SECONDS) }
						return Blocked(result, stock)
					} finally {
						holder.rollback()
					}
				}
			}
		} finally {
			worker.shutdownNow()
			check(worker.awaitTermination(WORKER_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) { "워커가 끝나지 않았다" }
		}
	}

	private fun lockCommitKey(holder: Connection) {
		holder.prepareStatement("select pg_advisory_xact_lock(?)").use { statement ->
			statement.setLong(1, COMMIT_LOCK_KEY)
			statement.executeQuery().close()
		}
	}

	// 쓰기 트랜잭션과 같은 키(RedisHoldWrites.create의 lockUserTrain)다.
	private fun lockUserTrain(holder: Connection, trainId: Long) {
		holder.prepareStatement("select pg_advisory_xact_lock(?, ?)").use { statement ->
			statement.setInt(1, user.hashCode())
			statement.setInt(2, trainId.toInt())
			statement.executeQuery().close()
		}
	}

	// 테스트 DB에만 만든다. 함수는 테스트가 쥔 권고 락(bigint 하나짜리 키)을 기다린다. 애플리케이션의 권고 락(int 둘짜리 키)과 키 공간이 겹치지 않는다.
	private fun installTrigger(event: String, condition: String) {
		jdbc.execute(
			"""
			create or replace function test_wait_on_commit() returns trigger language plpgsql as $$
			begin
			  perform pg_advisory_xact_lock($COMMIT_LOCK_KEY);
			  return null;
			end
			$$
			""".trimIndent(),
		)
		jdbc.execute(
			"create constraint trigger test_wait_on_commit $event deferrable initially deferred " +
				"for each row when ($condition) execute function test_wait_on_commit()",
		)
	}

	private fun dropTrigger() {
		jdbc.execute("drop trigger if exists test_wait_on_commit on hold")
		jdbc.execute("drop function if exists test_wait_on_commit()")
	}

	private fun postHold(trainId: Long, seats: Int): Int =
		RestClient.create("http://localhost:$port").post()
			.uri("/trains/$trainId/holds")
			.header(USER_ID_HEADER, user)
			.header(REQUEST_KEY_HEADER, T1_KEY)
			.contentType(MediaType.APPLICATION_JSON)
			.body("""{"seats": $seats}""")
			.exchange { _, response -> response.statusCode.value() }

	// 이 테스트 동안 남은 완료 기록 줄. 한 테스트에서 분류를 기록하는 쓰기는 하나다.
	private fun completionRecord(output: CapturedOutput): String {
		val lines = output.all.lines().filter { "beforeCommit=" in it }
		assertEquals(1, lines.size, "완료 기록이 하나여야 한다: $lines")
		return lines.single()
	}

	private fun newTrain(totalSeats: Int): Train =
		trains.save(Train(totalSeats = totalSeats, availableSeats = totalSeats, unitPrice = 50_000))
			.also { fixture.load(it.id!!, totalSeats) }

	private fun holdsOf(userId: String): List<Hold> = holds.findAll().filter { it.userId == userId }

	private companion object {
		const val T1_KEY = "t1-key"
		const val COMMIT_LOCK_KEY = 91_000_001L
		// 지연 트리거가 COMMIT 안에서 권고 락을 기다린다. pg_stat_activity의 문장은 COMMIT이다.
		const val COMMIT_PHRASE = "COMMIT"
		// 쓰기 트랜잭션의 권고 락 문장(HoldRepository.lockUserTrain, SQL 로그에서 확인).
		const val USER_TRAIN_LOCK_PHRASE = "pg_advisory_xact_lock(\$1, \$2)"
		val OBSERVE_TIMEOUT: Duration = Duration.ofSeconds(10)
		val WORKER_TIMEOUT: Duration = Duration.ofSeconds(10)
	}
}
