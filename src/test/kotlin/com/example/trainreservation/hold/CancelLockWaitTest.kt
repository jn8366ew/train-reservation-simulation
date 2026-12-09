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
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

// 명세 12절 선점 경합: 다른 트랜잭션이 1석을 차감하고 커밋하지 않은 동안 선점 취소가 열차 재고 행에서 기다린다.
// 취소는 생성 구현을 부르지 않으므로 생성 방식에 따라 달라지지 않는다(ADR 0009).
//
// 전제와 한계: 이 구간에 테스트가 띄운 호출은 하나뿐이고, 테스트는 JVM 하나에서 차례로 돈다(병렬 포크 없음).
// 그 연결이 워커의 호출이라는 것은 소거로 판단한 것이다. 최종 결과 단언은 호출 식별을 대신하지 않는다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class CancelLockWaitTest {

	@Autowired
	lateinit var service: HoldService

	@Autowired
	lateinit var trains: TrainRepository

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
	fun `12절 선점 경합 - 차감을 쥔 트랜잭션이 커밋된 뒤 기다리던 취소가 좌석을 반환한다`() {
		// 만료 작업이 돌면 열차 행을 기다리는 문장이 취소와 같아 소거가 깨진다. 꺼져 있지 않으면 바로 실패한다.
		assertTrue(context.getBeanNamesForType(ExpirationScheduler::class.java).isEmpty(), "만료 작업이 켜져 있다")
		assertTrue(context.getBeanNamesForType(RecoveryScheduler::class.java).isEmpty(), "복구 작업이 켜져 있다")

		clock.now = Instant.parse("2026-12-01T10:00:00Z")
		val train = trains.save(Train(totalSeats = 10, availableSeats = 10, unitPrice = 50_000))
		val owner = "user-" + UUID.randomUUID()
		val target = assertIs<HoldCreation.Created>(service.create(owner, train.id!!, seats = 2, requestKey = "k1")).hold

		val worker = Executors.newSingleThreadExecutor()
		dataSource.connection.use { holder ->
			LockWaitObserver(dataSource).use { observer ->
				holder.autoCommit = false
				var committed = false
				try {
					// 준비용 선점은 실제 호출(취소)과 사용자·요청 키가 다르다. INSERT와 차감을 함께 해 끝의 공용 검사(I1)가 성립하게 한다.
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

					assertEquals(0, observer.candidates(holderPid, TRAIN_LOCK_PHRASE), "워커를 띄우기 전인데 후보가 있다")
					val cancel = worker.submit<HoldCancellation> { service.cancel(owner, target.id!!) }
					observer.awaitExactlyOne(holderPid, TRAIN_LOCK_PHRASE, OBSERVE_TIMEOUT)

					holder.commit()
					committed = true
					assertIs<HoldCancellation.Cancelled>(cancel.get(WORKER_TIMEOUT.toSeconds(), TimeUnit.SECONDS))
				} finally {
					if (!committed) holder.rollback()
					worker.shutdownNow()
				}
			}
		}

		// 처음 10 − 취소 대상 2 − 테스트 쪽 1 + 취소한 2
		assertEquals(9, trains.findById(train.id!!).orElseThrow().availableSeats)
	}

	private companion object {
		// 취소가 열차 재고 행을 잠그는 조회의 구문(TrainRepository.findByIdForUpdate, SQL 로그에서 확인).
		const val TRAIN_LOCK_PHRASE = "from train t1_0 where t1_0.id=\$1 for no key update"
		val OBSERVE_TIMEOUT: Duration = Duration.ofSeconds(10)
		val WORKER_TIMEOUT: Duration = Duration.ofSeconds(10)
	}
}
