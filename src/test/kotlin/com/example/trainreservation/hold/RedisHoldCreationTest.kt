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
import org.springframework.jdbc.core.JdbcTemplate
import kotlin.test.assertEquals
import kotlin.test.fail

// 선점 생성 테스트를 Redis 방식에 돌린다(ADR 0010 T14의 생성 부분, 작업 규칙 6절). 판매 가능 수량은 Redis의 잔여(R)로 읽는다.
// 이 가운데 Redis 방식에서 따로 대응하는 것: "사용자 한도를 넘으면"은 T5(확보 → 쓰기에서 롤백 → 되돌림), "한도 초과와 재고 부족이 함께면"은 T12,
// "수량이 양의 정수가 아니면"은 수량 검증이 스크립트보다 먼저인지, "없는 열차로"는 열차 확인이 확보보다 먼저인지를 본다.
// 수량 0이나 없는 열차가 스크립트에 닿으면 신뢰 표시가 지워지거나 503이 된다. 그래서 테스트마다 끝에 신뢰 표시가 남았는지 본다.
@Import(TestcontainersConfiguration::class, RedisTestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["reservation.hold-creation=redis", "logging.level.org.hibernate.SQL=debug"])
class RedisHoldCreationTest : HoldCreationTest() {

	@Autowired
	lateinit var store: RedisSeatStore

	@Autowired
	lateinit var redis: StringRedisTemplate

	@Autowired
	lateinit var jdbc: JdbcTemplate

	private val fixture by lazy { RedisStockFixture(redis) }

	// DB와 Redis를 같은 범위로 초기화한다. 공용 불변 조건 검사가 DB의 모든 열차에 재고 키가 있기를 요구하기 때문이다.
	@BeforeEach
	fun resetStores() {
		jdbc.execute(TRUNCATE)
		fixture.reset()
	}

	@AfterEach
	fun trustRemains() = assertEquals("1", fixture.valid())

	override fun newTrain(totalSeats: Int): Train =
		super.newTrain(totalSeats).also { fixture.load(it.id!!, totalSeats) }

	// 접근 빈의 잔여 조회로 읽는다. 신뢰 표시가 지워졌다면 여기서 실패한다.
	override fun availableSeats(train: Train): Int =
		when (val result = store.available(train.id!!)) {
			is RedisStockResult.Available -> result.seats
			RedisStockResult.NoStockKey, RedisStockResult.Untrusted -> fail("잔여 조회 결과가 Available이 아니다: $result")
		}

	companion object {
		const val TRUNCATE = "truncate table reservation, payment_attempt, hold_seat, seat, hold, train"
	}
}
