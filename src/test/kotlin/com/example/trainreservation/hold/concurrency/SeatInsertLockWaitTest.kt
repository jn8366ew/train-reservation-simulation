package com.example.trainreservation.hold.concurrency

import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldRejection
import com.example.trainreservation.hold.scheduler.HoldExpirationScheduler
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.payment.scheduler.PaymentRecoveryScheduler
import com.example.trainreservation.support.clock.TestClock
import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.concurrency.LockWaitObserver
import com.example.trainreservation.support.concurrency.backendPid
import com.example.trainreservation.support.container.TestcontainersConfiguration
import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.domain.SeatNumber
import com.example.trainreservation.train.domain.Train
import com.example.trainreservation.train.repository.TrainRepository
import com.example.trainreservation.train.service.TrainQueryService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Connection
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

// 명세 12절 선점 경합 "좌석 연결의 삽입에서 기다린 선점 생성", 작업 규칙 6절 "락 대기를 확인하며 순서를 통제".
// 다른 트랜잭션(테스트의 holder)이 같은 좌석에 활성 연결을 넣고 커밋하지 않은 동안, 선점 생성이 좌석 연결 삽입에서 기다린다.
// holder가 커밋하면 건너뛰어 SEAT_TAKEN, 롤백하면 넣어 성공한다(명세 8절). 한 테스트에서 둘을 차례로 보면 첫 결과가 둘째 준비에 남아 둘로 나눴다.
// 확인 범위는 미커밋 삽입을 기다리는 경우다. 취소가 기존 연결을 비활성화하는 동안의 대기는 이 테스트가 보지 않는다.
//
// 전제와 한계: 이 구간에 테스트가 띄운 호출은 하나뿐이고, 테스트는 JVM 하나에서 차례로 돈다(병렬 포크 없음).
// 그 연결이 워커의 호출이라는 것은 소거로 판단한 것이다. 최종 결과 단언은 호출 식별을 대신하지 않는다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class SeatInsertLockWaitTest {

    @Autowired
    lateinit var service: HoldCommandService

    @Autowired
    lateinit var trains: TrainRepository

    @Autowired
    lateinit var trainQueries: TrainQueryService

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
    fun `12절 선점 경합 - 좌석 연결의 삽입에서 기다린 선점 생성은 상대가 커밋하면 SEAT_TAKEN으로 거절되고 선점이 남지 않는다`() {
        val train = newTrain()
        val user = "user-" + UUID.randomUUID()
        val other = "user-" + UUID.randomUUID()

        val (otherHoldId, result) = waitOnSeatInsert(train, user, other, commit = true)

        assertEquals(HoldCreation.Rejected(HoldRejection.SEAT_TAKEN), result)
        assertEquals(0, jdbc.queryForObject("select count(*) from hold where user_id = ?", Int::class.java, user))
        assertEquals(listOf(otherHoldId), activeHoldIdsOfA1(train))
        assertEquals(9, trainQueries.getAvailableSeats(train.id!!))
    }

    @Test
    fun `12절 선점 경합 - 좌석 연결의 삽입에서 기다린 선점 생성은 상대가 롤백하면 그 좌석을 잡는다`() {
        val train = newTrain()
        val user = "user-" + UUID.randomUUID()
        val other = "user-" + UUID.randomUUID()

        val (_, result) = waitOnSeatInsert(train, user, other, commit = false)

        val created = assertIs<HoldCreation.Created>(result)
        assertEquals(listOf(SeatNumber('A', 1)), created.hold.seats)
        assertEquals(listOf(created.hold.id), activeHoldIdsOfA1(train))
        assertEquals(0, jdbc.queryForObject("select count(*) from hold where user_id = ?", Int::class.java, other))
        assertEquals(9, trainQueries.getAvailableSeats(train.id!!))
    }

    // holder가 다른 사용자(other)의 선점과 A1의 활성 연결을 넣고 쥔 채, user의 A1 요청이 좌석 연결 삽입에서 기다리는 것을 본 뒤
    // holder를 커밋하거나 롤백하고 워커의 결과를 돌려준다. 첫 값은 holder가 넣은 선점의 id다.
    private fun waitOnSeatInsert(train: Train, user: String, other: String, commit: Boolean): Pair<Long, HoldCreation> {
        // 만료·복구 작업이 돌면 소거의 전제(이 구간의 호출은 하나)가 깨진다. 꺼져 있지 않으면 바로 실패한다.
        assertTrue(context.getBeanNamesForType(HoldExpirationScheduler::class.java).isEmpty(), "만료 작업이 켜져 있다")
        assertTrue(context.getBeanNamesForType(PaymentRecoveryScheduler::class.java).isEmpty(), "복구 작업이 켜져 있다")

        val worker = Executors.newSingleThreadExecutor()
        return dataSource.connection.use { holder ->
            LockWaitObserver(dataSource).use { observer ->
                holder.autoCommit = false
                var ended = false
                try {
                    // 권고 락은 잡지 않는다. user와 사용자가 달라 겹치지 않지만, 기다리는 곳을 좌석 연결 삽입 하나로 좁히기 위해서다.
                    // 선점과 연결을 함께 넣어 커밋했을 때 끝의 공용 검사(I1 (다), (라))가 성립하게 한다.
                    val otherHoldId = insertHoldWithA1(holder, train, other)
                    val holderPid = backendPid(holder)

                    assertEquals(0, observer.candidates(holderPid, INSERT_PHRASE), "워커를 띄우기 전인데 후보가 있다")
                    val create = worker.submit<HoldCreation> {
                        service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1"), "k1"))
                    }
                    try {
                        observer.awaitExactlyOne(holderPid, INSERT_PHRASE, OBSERVE_TIMEOUT)
                    } catch (e: AssertionError) {
                        // 기다림이 관측되지 않은 경우 holder를 끝내기 전의 워커 상태를 남긴다(13-4b 작업 지시 4절 6).
                        // 제한 시간이 지난 것만으로는 대기 없이 삽입했다고 볼 수 없어서다.
                        throw AssertionError("${e.message} / holder를 끝내기 전 워커: ${workerState(create)}", e)
                    }

                    if (commit) holder.commit() else holder.rollback()
                    ended = true
                    otherHoldId to create.get(WORKER_TIMEOUT.toSeconds(), TimeUnit.SECONDS)
                } finally {
                    if (!ended) holder.rollback()
                    worker.shutdownNow()
                }
            }
        }
    }

    private fun insertHoldWithA1(holder: Connection, train: Train, other: String): Long {
        val holdId = holder.prepareStatement(
            "insert into hold (train_id, user_id, seats, amount, status, expires_at, request_key) values (?, ?, 1, ?, 'ACTIVE', ?, ?) returning id",
        ).use { insert ->
            insert.setLong(1, train.id!!)
            insert.setString(2, other)
            // 금액은 특등 A1 한 석의 단가다(I10). 테스트 열차를 만든 값에서 가져온다.
            insert.setLong(3, train.firstClassUnitPrice)
            insert.setTimestamp(4, Timestamp.from(clock.instant().plus(Duration.ofMinutes(5))))
            insert.setString(5, "k-holder")
            insert.executeQuery().use { rows ->
                rows.next()
                rows.getLong(1)
            }
        }
        val linked = holder.prepareStatement(
            "insert into hold_seat (hold_id, seat_id, active) select ?, id, true from seat where train_id = ? and car = 'A' and no = 1",
        ).use { insert ->
            insert.setLong(1, holdId)
            insert.setLong(2, train.id!!)
            insert.executeUpdate()
        }
        assertEquals(1, linked)
        return holdId
    }

    private fun workerState(create: Future<HoldCreation>): String = if (!create.isDone) {
        "아직 끝나지 않음"
    } else {
        try {
            "정상 완료 ${create.get()}"
        } catch (e: ExecutionException) {
            "예외로 끝남 ${e.cause}"
        }
    }

    private fun activeHoldIdsOfA1(train: Train): List<Long> = jdbc.query(
        "select hs.hold_id from hold_seat hs join seat s on s.id = hs.seat_id where s.train_id = ? and s.car = 'A' and s.no = 1 and hs.active order by hs.hold_id",
        { row, _ -> row.getLong(1) },
        train.id!!,
    )

    private fun newTrain(): Train {
        clock.now = Instant.parse("2026-12-01T10:00:00Z")
        return saveTrainWithSeats(
            trains,
            jdbc,
            ALL_SEAT_NUMBERS.take(10),
            unitPrice = 30_000,
            firstClassUnitPrice = 50_000,
        )
    }

    private companion object {
        // 좌석 연결 삽입의 앞부분(13-4a SQL 로그). on conflict까지 넣지 않는다.
        // on conflict 없는 삽입이 기다리는 변형에서도 관측은 성공하고, 결과 단언에서 실패하게 하려는 것이다.
        const val INSERT_PHRASE = "insert into hold_seat"
        val OBSERVE_TIMEOUT: Duration = Duration.ofSeconds(10)
        val WORKER_TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
