package com.example.trainreservation.hold

import com.example.trainreservation.RedisTestcontainersConfiguration
import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.train.Train
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import kotlin.test.assertEquals
import kotlin.test.fail

// 선점 생성의 동시성 테스트를 Redis 방식에 돌린다(ADR 0010 T14의 동시성 부분). 판매 가능 수량은 Redis의 잔여(R)로 읽는다.
// "같은 요청 키의 동시 요청"이 T4다. 끝난 뒤 R = T − n은 진 쪽(고유 제약 위반)의 확보가 되돌려졌다는 것을 본다.
// 유일 제약 위반을 실제로 지났는지는 SQL 로그(SQLState 23505)로 따로 확인한다. 모든 요청이 읽기 단계에서 끝난 반복은 되돌림의 증거가 아니다.
// SQL 로그는 그 확인을 위해 켠다.
@Import(TestcontainersConfiguration::class, RedisTestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["reservation.hold-creation=redis", "logging.level.org.hibernate.SQL=debug"])
class RedisConcurrentHoldTest : ConcurrentHoldTest() {

	@Autowired
	lateinit var store: RedisSeatStore

	@Autowired
	lateinit var redis: StringRedisTemplate

	private val fixture by lazy { RedisStockFixture(redis) }

	// DB와 Redis를 같은 범위로 초기화한다(RedisHoldCreationTest와 같은 이유).
	@BeforeEach
	fun resetStores() {
		jdbc.execute(RedisHoldCreationTest.TRUNCATE)
		fixture.reset()
	}

	@AfterEach
	fun trustRemains() = assertEquals("1", fixture.valid())

	override fun newTrain(totalSeats: Int): Train =
		super.newTrain(totalSeats).also { fixture.load(it.id!!, totalSeats) }

	override fun availableSeats(train: Train): Int =
		when (val result = store.available(train.id!!)) {
			is RedisStockResult.Available -> result.seats
			RedisStockResult.NoStockKey, RedisStockResult.Untrusted -> fail("잔여 조회 결과가 Available이 아니다: $result")
		}
}
