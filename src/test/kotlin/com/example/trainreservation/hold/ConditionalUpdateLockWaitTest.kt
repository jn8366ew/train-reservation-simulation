package com.example.trainreservation.hold

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.payment.RecoveryScheduler
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.LockWaitObserver
import com.example.trainreservation.support.TestClock
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.support.backendPid
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 명세 12절 선점 경합: 잔여 1석에서 다른 트랜잭션이 잔여를 0으로 줄이고 커밋하지 않은 동안,
// 조건부 UPDATE 방식의 선점 생성이 읽기 단계를 지나 재고 차감에서 기다린다.
// 조건부 UPDATE 방식에만 돈다. "읽기를 통과한 뒤 재고 차감에서 기다리는" 경로는 이 방식에만 있다.
// `v1-quantity`의 비관적 락 방식은 열차 행 락을 얻은 뒤에 재고를 읽었다(ADR 0009).
//
// 전제와 한계: 이 구간에 테스트가 띄운 호출은 하나뿐이고, 테스트는 JVM 하나에서 차례로 돈다(병렬 포크 없음).
// 그 연결이 워커의 호출이라는 것은 소거로 판단한 것이다. 최종 결과 단언은 호출 식별을 대신하지 않는다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class ConditionalUpdateLockWaitTest {

	@Autowired
	lateinit var service: HoldService

	@Autowired
	lateinit var trains: TrainRepository

	@Autowired
	lateinit var jdbc: JdbcTemplate

	@Autowired
	lateinit var dataSource: DataSource

	@Autowired
	lateinit var clock: TestClock

	@Autowired
	lateinit var context: ApplicationContext

	@Autowired
	lateinit var invariants: InvariantCheck

	@AfterEach
	fun checkInvariants() = invariants.assertAll()

	@Test
	fun `12절 선점 경합 - 읽기 단계를 지나 재고 차감에서 기다린 생성은 상대가 커밋하면 재고 부족으로 거절되고 선점이 남지 않는다`() {
		// 만료 작업이 돌면 소거의 전제(이 구간의 호출은 하나)가 깨진다. 꺼져 있지 않으면 바로 실패한다.
		assertTrue(context.getBeanNamesForType(ExpirationScheduler::class.java).isEmpty(), "만료 작업이 켜져 있다")
		assertTrue(context.getBeanNamesForType(RecoveryScheduler::class.java).isEmpty(), "복구 작업이 켜져 있다")

		clock.now = Instant.parse("2026-12-01T10:00:00Z")
		val train = trains.save(Train(totalSeats = 1, availableSeats = 1, unitPrice = 50_000))
		val user = "user-" + UUID.randomUUID()

		val worker = Executors.newSingleThreadExecutor()
		dataSource.connection.use { holder ->
			LockWaitObserver(dataSource).use { observer ->
				holder.autoCommit = false
				var committed = false
				try {
					// 준비용 선점은 실제 호출과 사용자·요청 키가 다르다. INSERT와 차감을 함께 해 끝의 공용 검사(I1)가 성립하게 한다.
					// FOR UPDATE를 쓰지 않고 재고 열만 바꾸는 UPDATE로 열차 행을 쥔다.
					holder.prepareStatement(
						"insert into hold (train_id, user_id, seats, amount, status, expires_at, request_key) values (?, ?, 1, ?, 'ACTIVE', ?, ?)",
					).use { insert ->
						insert.setLong(1, train.id!!)
						insert.setString(2, "user-" + UUID.randomUUID())
						// 금액은 1석의 단가다. 테스트 열차를 만든 값에서 가져온다.
						insert.setLong(3, train.unitPrice)
						insert.setTimestamp(4, Timestamp.from(clock.instant().plus(Duration.ofMinutes(5))))
						insert.setString(5, "k-holder")
						insert.executeUpdate()
					}
					val updated = holder.prepareStatement(
						"update train set available_seats = available_seats - 1 where id = ? and available_seats >= 1",
					).use { update ->
						update.setLong(1, train.id!!)
						update.executeUpdate()
					}
					assertEquals(1, updated)
					val holderPid = backendPid(holder)

					assertEquals(0, observer.candidates(holderPid, DECREMENT_PHRASE), "워커를 띄우기 전인데 후보가 있다")
					// 읽기 단계는 커밋된 잔여 1을 보고 통과한다. 쓰기 트랜잭션의 조건부 UPDATE가 테스트의 열차 행 락을 기다린다.
					val create = worker.submit<HoldCreation> { service.create(user, train.id!!, seats = 1, requestKey = "k1") }
					observer.awaitExactlyOne(holderPid, DECREMENT_PHRASE, OBSERVE_TIMEOUT)

					holder.commit()
					committed = true
					assertEquals(
						HoldCreation.Rejected(HoldRejection.NOT_ENOUGH_SEATS),
						create.get(WORKER_TIMEOUT.toSeconds(), TimeUnit.SECONDS),
					)
				} finally {
					if (!committed) holder.rollback()
					worker.shutdownNow()
				}
			}
		}

		assertEquals(0, jdbc.queryForObject("select count(*) from hold where user_id = ?", Int::class.java, user))
		assertEquals(0, trains.findById(train.id!!).orElseThrow().availableSeats)
	}

	private companion object {
		// 조건부 UPDATE의 앞부분(SQL 로그에서 확인). 조건 부분(available_seats >=)으로 잡지 않는다.
		// 조건을 뺀 변형에서도 같은 문장이 기다리게 해, 그 변형이 관측이 아니라 결과 단언에서 실패하게 한다.
		const val DECREMENT_PHRASE = "update train set available_seats"
		val OBSERVE_TIMEOUT: Duration = Duration.ofSeconds(10)
		val WORKER_TIMEOUT: Duration = Duration.ofSeconds(10)
	}
}
