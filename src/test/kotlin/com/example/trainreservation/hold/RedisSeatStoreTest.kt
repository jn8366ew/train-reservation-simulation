package com.example.trainreservation.hold

import com.example.trainreservation.RedisTestcontainersConfiguration
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnectionAutoConfiguration
import org.springframework.data.redis.core.StringRedisTemplate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

// Redis 방식에만 있는 경로라 이 방식에만 돌린다(작업 규칙 6절). 계층은 통합(실제 Redis)이고 접근 빈을 직접 부른다(ADR 0010 테스트).
// 10-1b에는 Redis 방식의 HoldCreator가 없어 전체 애플리케이션을 띄우지 않는다. 접근 빈과 Redis 설정만 띄운다.
// 불변 조건 공용 검사는 실행하지 않는다. 접근 빈만 부르고 DB를 건드리지 않아 S가 없다(HTTP 구현의 계약 테스트와 같은 이유).
@SpringBootTest(
	classes = [RedisSeatStore::class, RedisSeatStoreConfiguration::class, RedisTestcontainersConfiguration::class],
	properties = ["reservation.hold-creation=redis"],
)
@ImportAutoConfiguration(ServiceConnectionAutoConfiguration::class, DataRedisAutoConfiguration::class)
class RedisSeatStoreTest {

	@Autowired
	lateinit var store: RedisSeatStore

	@Autowired
	lateinit var redis: StringRedisTemplate

	private val fixture by lazy { RedisStockFixture(redis) }

	@BeforeEach
	fun load() = fixture.reset(TRAIN_A to "10")

	@Test
	fun `12절 Redis 방식의 재고 - 같은 실행 번호로 확보와 되돌림을 두 번씩 부르고 되돌린 실행 번호로 확보를 다시 부른다(T2)`() {
		val execution = UUID.randomUUID()

		assertEquals(RedisStockResult.Reserved, store.reserve(execution, TRAIN_A, 3))
		assertEquals("7", fixture.stock(TRAIN_A))
		assertEquals(RedisStockResult.Reserved, store.reserve(execution, TRAIN_A, 3))
		assertEquals("7", fixture.stock(TRAIN_A))
		assertEquals(RedisStockResult.Undone, store.undo(execution))
		assertEquals("10", fixture.stock(TRAIN_A))
		assertEquals(RedisStockResult.AlreadyUndone, store.undo(execution))
		assertEquals("10", fixture.stock(TRAIN_A))
		assertEquals(RedisStockResult.AlreadyUndone, store.reserve(execution, TRAIN_A, 3))
		assertEquals("10", fixture.stock(TRAIN_A))

		assertEquals(mapOf("train" to "$TRAIN_A", "seats" to "3", "state" to "UNDONE"), fixture.record(execution))
		assertEquals("1", fixture.valid())
	}

	@Test
	fun `12절 Redis 방식의 재고 - 같은 선점의 반환을 두 번 부르면 가산은 한 번이다(T3)`() {
		assertEquals(RedisStockResult.Released, store.release(HOLD, TRAIN_A, 3))
		assertEquals("13", fixture.stock(TRAIN_A))
		assertEquals(RedisStockResult.AlreadyReleased, store.release(HOLD, TRAIN_A, 3))
		assertEquals("13", fixture.stock(TRAIN_A))

		assertEquals("1", fixture.released(HOLD))
		assertEquals("1", fixture.valid())
	}

	@Test
	fun `12절 Redis 방식의 재고 - 재고 키가 없는 열차의 확보와 반환은 키를 만들지 않고 다른 열차는 받는다(T16 가, 접근 빈 수준)`() {
		assertEquals(RedisStockResult.NoStockKey, store.reserve(UUID.randomUUID(), TRAIN_B, 3))
		assertEquals(RedisStockResult.NoStockKey, store.release(HOLD, TRAIN_B, 3))

		assertNull(fixture.stock(TRAIN_B))
		assertEquals("1", fixture.valid())
		assertEquals(RedisStockResult.Reserved, store.reserve(UUID.randomUUID(), TRAIN_A, 3))
	}

	@Test
	fun `12절 Redis 방식의 재고 - 기존 실행 번호로 열차나 수량을 바꾼 확보는 인자 불일치이고 R과 기록이 바뀌지 않는다(T16 나, 접근 빈 수준)`() {
		// 열차 B에도 정상 재고 키를 둔다. 재고 키 없음과 인자 불일치의 우선순위를 이 테스트가 정하지 않게 한다.
		fixture.reset(TRAIN_A to "10", TRAIN_B to "10")
		val execution = UUID.randomUUID()

		assertEquals(RedisStockResult.Reserved, store.reserve(execution, TRAIN_A, 3))
		assertEquals("7", fixture.stock(TRAIN_A))
		assertEquals(RedisStockResult.ArgumentMismatch, store.reserve(execution, TRAIN_B, 3))
		assertEquals(RedisStockResult.ArgumentMismatch, store.reserve(execution, TRAIN_A, 4))

		assertEquals("7", fixture.stock(TRAIN_A))
		assertEquals("10", fixture.stock(TRAIN_B))
		assertEquals(mapOf("train" to "$TRAIN_A", "seats" to "3", "state" to "RESERVED"), fixture.record(execution))
		assertEquals("1", fixture.valid())
	}

	@Test
	fun `12절 Redis 방식의 재고 - 신뢰 표시가 없으면 되돌림은 가산하지 않고 믿을 수 없음을 돌려준다(접근 빈 수준)`() {
		val execution = UUID.randomUUID()
		assertEquals(RedisStockResult.Reserved, store.reserve(execution, TRAIN_A, 3))
		fixture.removeValid()

		assertEquals(RedisStockResult.Untrusted, store.undo(execution))

		assertEquals("7", fixture.stock(TRAIN_A))
		assertEquals(mapOf("train" to "$TRAIN_A", "seats" to "3", "state" to "RESERVED"), fixture.record(execution))
	}

	@Test
	fun `12절 Redis 방식의 재고 - 신뢰 표시가 없으면 반환은 가산하지 않고 믿을 수 없음을 돌려준다(접근 빈 수준)`() {
		fixture.removeValid()

		assertEquals(RedisStockResult.Untrusted, store.release(HOLD, TRAIN_A, 3))

		assertEquals("10", fixture.stock(TRAIN_A))
		assertNull(fixture.released(HOLD))
	}

	@Test
	fun `8절 예상한 검증 거절과 16절 수량 - 9자리를 넘는 수량의 확보는 정해진 결과 부족이고 R과 기록과 신뢰 표시가 바뀌지 않는다`() {
		// 요청 본문 검증(0 이하만 거절)을 통과하는 Int 값이다. 클라이언트가 보낼 수 있는 값은 스크립트 오류(신뢰 표시 삭제)에 닿지 않아야 한다.
		val execution = UUID.randomUUID()

		assertEquals(RedisStockResult.NotEnough, store.reserve(execution, TRAIN_A, 1_000_000_000))

		assertEquals("10", fixture.stock(TRAIN_A))
		assertEquals(emptyMap(), fixture.record(execution))
		assertEquals("1", fixture.valid())
	}

	@Test
	fun `8절 Redis의 기록과 반영 - 기록이 없는 실행 번호의 되돌림은 가산하지 않고 기록 없음을 돌려준다`() {
		val execution = UUID.randomUUID()

		assertEquals(RedisStockResult.NoRecord, store.undo(execution))

		assertEquals("10", fixture.stock(TRAIN_A))
		assertEquals(emptyMap(), fixture.record(execution))
		assertEquals("1", fixture.valid())
	}

	companion object {
		const val TRAIN_A = 1L
		const val TRAIN_B = 2L
		const val HOLD = 100L
	}
}
