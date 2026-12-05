package com.example.trainreservation.web

import com.example.trainreservation.RedisTestcontainersConfiguration
import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.hold.RedisHoldCreationTest
import com.example.trainreservation.hold.RedisStockFixture
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.train.Train
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate

// 잔여 좌석 조회의 계약을 Redis 방식에 돌린다. 판매 가능 수량은 Redis의 잔여(R)다(명세 2절).
// 없는 열차는 Redis에서도 재고 키 없음이다. 열차 존재를 DB에서 먼저 보지 않으면 404가 503으로 바뀐다. 그 순서를 이 하위 클래스가 잡는다.
@Import(TestcontainersConfiguration::class, RedisTestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["reservation.hold-creation=redis"])
@AutoConfigureMockMvc
class RedisAvailableSeatsTest : AvailableSeatsTest() {

	@Autowired
	lateinit var redis: StringRedisTemplate

	@Autowired
	lateinit var jdbc: JdbcTemplate

	private val fixture by lazy { RedisStockFixture(redis) }

	// DB와 Redis를 같은 범위로 초기화한다(RedisHoldCreationTest와 같은 이유).
	@BeforeEach
	fun resetStores() {
		jdbc.execute(RedisHoldCreationTest.TRUNCATE)
		fixture.reset()
	}

	override fun newTrain(totalSeats: Int): Train =
		super.newTrain(totalSeats).also { fixture.load(it.id!!, totalSeats) }
}
