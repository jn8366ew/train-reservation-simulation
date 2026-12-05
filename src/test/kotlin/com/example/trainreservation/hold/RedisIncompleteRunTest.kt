package com.example.trainreservation.hold

import com.example.trainreservation.RedisTestcontainersConfiguration
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnectionAutoConfiguration
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.connection.ReturnType
import org.springframework.data.redis.core.RedisCallback
import org.springframework.data.redis.core.StringRedisTemplate
import org.testcontainers.containers.GenericContainer
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

// 명세 12절 "Redis 스크립트가 쓰기를 시작한 뒤 오류로 멈춘다"(ADR 0010 T15)의 스크립트·접근 빈 수준이다. 요청 수준의 503은 10-1c에서 확인한다.
// Redis 방식에만 있는 경로라 이 방식에만 돌린다(작업 규칙 6절). 불변 조건 공용 검사는 RedisSeatStoreTest와 같은 이유로 실행하지 않는다.
//
// 오류를 만드는 법: 테스트 컨테이너의 redis-cli로 default 사용자에게서 쓰기 명령 하나의 권한을 뺀다.
// 운영 스크립트와 접근 빈은 그대로 쓴다. 이 테스트의 Lettuce 연결은 default 사용자로 붙고, ACL 변경은 이미 맺은 연결에도 바로 적용된다.
// 그 적용은 redis-cli 연결의 별도 사용자로 확인했다(리뷰노트 10-1b 01-redis-check.md). 이 테스트와 같은 구성에서 확인한 것은 아니다.
// 보여 주는 것은 Redis 명령 오류를 처리하는 경로다. 쓰기 사이의 Lua 코드 오류, 실제 메모리 부족이나 서버 중단, 접근 빈의 보조 삭제는 보여 주지 않는다.
@SpringBootTest(
	classes = [RedisSeatStore::class, RedisSeatStoreConfiguration::class, RedisTestcontainersConfiguration::class],
	properties = ["reservation.hold-creation=redis"],
)
@ImportAutoConfiguration(ServiceConnectionAutoConfiguration::class, DataRedisAutoConfiguration::class)
class RedisIncompleteRunTest {

	@Autowired
	lateinit var store: RedisSeatStore

	@Autowired
	lateinit var redis: StringRedisTemplate

	@Autowired
	lateinit var container: GenericContainer<*>

	private val fixture by lazy { RedisStockFixture(redis) }

	// 뺀 명령. 정리에서 그 명령만 되돌린다(reset으로 권한 전체를 덮어쓰지 않는다).
	private var denied: String? = null

	@BeforeEach
	fun load() = fixture.reset(TRAIN_A to "10")

	// 테스트가 실패해도 실행된다. 되돌리기가 실패하면 예외로 드러난다.
	@AfterEach
	fun restoreAcl() {
		val command = denied ?: return
		denied = null
		acl("+$command")
	}

	// 사례마다 뺄 명령은 그 스크립트의 다른 단계(검증의 읽기 GET·HGETALL, 신뢰 표시의 DEL)와 겹치지 않는다.
	enum class DeniedWrite(val command: String) {
		RESERVE_FIRST_WRITE("decrby"),
		RESERVE_AFTER_FIRST_WRITE("hset"),
		UNDO_FIRST_WRITE("hset"),
		UNDO_AFTER_FIRST_WRITE("incrby"),
		RELEASE_FIRST_WRITE("set"),
		RELEASE_AFTER_FIRST_WRITE("incrby"),
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(DeniedWrite::class)
	fun `12절 Redis 방식의 재고 - 쓰기 명령이 오류면 스크립트가 신뢰 표시를 지우고 다음 변경을 하지 않는다(T15, 스크립트 수준)`(case: DeniedWrite) {
		val execution = UUID.randomUUID()
		// 준비 데이터는 권한을 바꾸기 전에 만든다.
		val call = when (case) {
			DeniedWrite.RESERVE_FIRST_WRITE, DeniedWrite.RESERVE_AFTER_FIRST_WRITE -> store.reserveCall(execution, TRAIN_A, 3)
			DeniedWrite.UNDO_FIRST_WRITE, DeniedWrite.UNDO_AFTER_FIRST_WRITE -> {
				assertEquals(RedisStockResult.Reserved, store.reserve(execution, TRAIN_A, 3))
				store.undoCall(execution)
			}
			DeniedWrite.RELEASE_FIRST_WRITE, DeniedWrite.RELEASE_AFTER_FIRST_WRITE -> store.releaseCall(HOLD, TRAIN_A, 3)
		}
		val sha = load(call)
		deny(case.command)

		val error = evalShaError(sha, call)

		// 의도한 쓰기에서 실패했는지를 오류 메시지의 명령 이름으로 확인한다.
		println("T15 관측 오류 [$case]: $error")
		assertTrue(error.contains("'${case.command}'"), error)
		assertNull(fixture.valid())
		when (case) {
			DeniedWrite.RESERVE_FIRST_WRITE -> {
				assertEquals("10", fixture.stock(TRAIN_A))
				assertEquals(emptyMap(), fixture.record(execution))
			}
			DeniedWrite.RESERVE_AFTER_FIRST_WRITE -> {
				// 기록 없는 차감이 남는다. 덜 파는 쪽이다(쓰기 순서).
				assertEquals("7", fixture.stock(TRAIN_A))
				assertEquals(emptyMap(), fixture.record(execution))
			}
			DeniedWrite.UNDO_FIRST_WRITE -> {
				assertEquals("7", fixture.stock(TRAIN_A))
				assertEquals(mapOf("train" to "$TRAIN_A", "seats" to "3", "state" to "RESERVED"), fixture.record(execution))
			}
			DeniedWrite.UNDO_AFTER_FIRST_WRITE -> {
				// 되돌릴 수 없는 차감이 남는다. 덜 파는 쪽이다.
				assertEquals("7", fixture.stock(TRAIN_A))
				assertEquals(mapOf("train" to "$TRAIN_A", "seats" to "3", "state" to "UNDONE"), fixture.record(execution))
			}
			DeniedWrite.RELEASE_FIRST_WRITE -> {
				assertEquals("10", fixture.stock(TRAIN_A))
				assertNull(fixture.released(HOLD))
			}
			DeniedWrite.RELEASE_AFTER_FIRST_WRITE -> {
				// 반환되지 않은 좌석이 남는다. 덜 파는 쪽이다.
				assertEquals("10", fixture.stock(TRAIN_A))
				assertEquals("1", fixture.released(HOLD))
			}
		}
	}

	@Test
	fun `12절 Redis 방식의 재고 - 재고 값이 정상 정수가 아니면 반환은 쓰지 않고 신뢰 표시를 지운다(T15 라, 쓰기 전)`() {
		fixture.reset(TRAIN_A to "abc")
		val call = store.releaseCall(HOLD, TRAIN_A, 3)

		val error = evalShaError(load(call), call)

		println("T15 관측 오류 [쓰기 전, 재고 값 abc]: $error")
		assertEquals("SEATSTORE invalid stock value", error)
		assertNull(fixture.valid())
		assertEquals("abc", fixture.stock(TRAIN_A))
		assertNull(fixture.released(HOLD))
	}

	@Test
	fun `12절 Redis 방식의 재고 - 필드가 빠진 확보 기록에는 되돌림이 가산하지 않고 신뢰 표시를 지운다(T15 마, 쓰기 전)`() {
		val execution = UUID.randomUUID()
		val incomplete = mapOf("train" to "$TRAIN_A", "state" to "RESERVED")
		fixture.writeRecord(execution, incomplete)
		val call = store.undoCall(execution)

		val error = evalShaError(load(call), call)

		println("T15 관측 오류 [쓰기 전, seats 없는 기록]: $error")
		assertEquals("SEATSTORE invalid exec record", error)
		assertNull(fixture.valid())
		assertEquals("10", fixture.stock(TRAIN_A))
		assertEquals(incomplete, fixture.record(execution))
	}

	@Test
	fun `12절 Redis 방식의 재고 - 접근 빈은 스크립트 오류를 정해진 결과가 아닌 예외로 올리고 그 뒤에는 믿을 수 없음이다(T15, 접근 빈 수준)`() {
		deny("incrby")

		val error = assertFailsWith<SeatStoreScriptError> { store.release(HOLD, TRAIN_A, 3) }

		println("T15 관측 오류 [접근 빈, 반환]: ${error.message}")
		assertTrue(error.message!!.contains("'incrby'"), error.message)
		restoreAcl()
		// 권한을 되돌려도 테스트 도우미로 다시 적재하기 전까지 받지 않는다.
		assertEquals(RedisStockResult.Untrusted, store.available(TRAIN_A))
		assertEquals(RedisStockResult.Untrusted, store.reserve(UUID.randomUUID(), TRAIN_A, 3))
		assertEquals("10", fixture.stock(TRAIN_A))
	}

	private fun deny(command: String) {
		denied = command
		acl("-$command")
	}

	private fun acl(rule: String) {
		val result = container.execInContainer("redis-cli", "ACL", "SETUSER", "default", rule)
		check(result.exitCode == 0 && result.stdout.trim() == "OK") {
			"ACL SETUSER default $rule 실패: exit=${result.exitCode}, stdout=${result.stdout}, stderr=${result.stderr}"
		}
	}

	// EVALSHA를 직접 부르기 전에 스크립트를 적재한다. 의도한 오류 대신 NOSCRIPT를 관측하지 않게 한다.
	private fun load(call: RedisSeatStore.ScriptCall): String {
		val sha = redis.execute(RedisCallback { it.scriptingCommands().scriptLoad(call.script.scriptAsString.toByteArray()) })
		assertEquals(call.script.sha1, sha)
		return sha!!
	}

	// 운영 스크립트를 접근 빈을 거치지 않고 실행한다. 접근 빈의 보조 삭제 없이, 스크립트 안에서 신뢰 표시를 지웠는지를 본다.
	private fun evalShaError(sha: String, call: RedisSeatStore.ScriptCall): String {
		val keysAndArgs = (call.keys + call.args).map { it.toByteArray() }.toTypedArray()
		val failure = assertFailsWith<DataAccessException> {
			redis.execute(RedisCallback { it.scriptingCommands().evalSha<Any>(sha, ReturnType.MULTI, call.keys.size, *keysAndArgs) })
		}
		return failure.mostSpecificCause.message ?: failure.toString()
	}

	companion object {
		const val TRAIN_A = 1L
		const val HOLD = 100L
	}
}
