package com.example.trainreservation.hold.integration

import com.example.trainreservation.hold.domain.Hold
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.CancelRejection
import com.example.trainreservation.hold.dto.result.HoldCancellation
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldResult
import com.example.trainreservation.hold.repository.HoldRepository
import com.example.trainreservation.hold.repository.HoldSeatRepository
import com.example.trainreservation.hold.scheduler.HoldExpirationJob
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.support.clock.TestClock
import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.container.TestcontainersConfiguration
import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.domain.Train
import com.example.trainreservation.train.repository.TrainRepository
import com.example.trainreservation.train.service.TrainQueryService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs

// 테스트마다 전용 열차와 사용자를 만든다. 만료 작업은 테스트가 직접 부른다(작업 규칙 6절).
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class HoldReleaseTest {

    @Autowired
    lateinit var service: HoldCommandService

    @Autowired
    lateinit var expirationJob: HoldExpirationJob

    @Autowired
    lateinit var trains: TrainRepository

    @Autowired
    lateinit var holds: HoldRepository

    @Autowired
    lateinit var trainQueries: TrainQueryService

    @Autowired
    lateinit var holdSeats: HoldSeatRepository

    @Autowired
    lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var clock: TestClock

    @Autowired
    lateinit var invariants: InvariantCheck

    private val user = "user-" + UUID.randomUUID()

    @AfterEach
    fun checkInvariants() = invariants.assertAll()

    @Test
    fun `H4 취소 - 선점을 취소하고 좌석을 반환한다`() {
        val train = newTrain()
        val hold = createHold(train, user, listOf("A1", "A2"), at = "2026-12-01T10:00:00Z")

        val result = service.cancelHold(user, hold.id)

        assertIs<HoldCancellation.Cancelled>(result)
        assertEquals(HoldStatus.CANCELLED, reload(hold).status)
        assertEquals(10, availableSeats(train))
    }

    @Test
    fun `4절 허용하지 않는 것 - 소유자가 아닌 사용자의 취소는 거절한다`() {
        val train = newTrain()
        val hold = createHold(train, user, listOf("A1", "A2"), at = "2026-12-01T10:00:00Z")
        val other = "user-" + UUID.randomUUID()

        val result = service.cancelHold(other, hold.id)

        assertEquals(HoldCancellation.Rejected(CancelRejection.NOT_OWNER), result)
        assertEquals(HoldStatus.ACTIVE, reload(hold).status)
        assertEquals(8, availableSeats(train))
    }

    @Test
    fun `H3 만료 작업 - 판정 시각이 만료 시각과 같은 선점부터 만료한다`() {
        val train = newTrain()
        val expiring = createHold(train, user, listOf("A1", "A2"), at = "2026-12-01T10:00:00Z")
        val remaining = createHold(train, user, listOf("A3", "A4"), at = "2026-12-01T10:01:00Z")
        clock.now = Instant.parse("2026-12-01T10:05:00Z")

        expirationJob.run()

        assertEquals(HoldStatus.EXPIRED, reload(expiring).status)
        assertEquals(HoldStatus.ACTIVE, reload(remaining).status)
        assertEquals(8, availableSeats(train))
    }

    @Test
    fun `12절 만료 처리가 중복 실행된다 - 두 번째 실행은 효과가 없다`() {
        val train = newTrain()
        val hold = createHold(train, user, listOf("A1", "A2"), at = "2026-12-01T10:00:00Z")
        clock.now = Instant.parse("2026-12-01T10:05:00Z")
        expirationJob.run()
        val afterFirst = reload(hold)

        expirationJob.run()

        val afterSecond = reload(hold)
        assertEquals(HoldStatus.EXPIRED, afterSecond.status)
        assertEquals(afterFirst.expiresAt, afterSecond.expiresAt)
        assertEquals(10, availableSeats(train))
    }

    @Test
    fun `12절 반환 뒤 이력, I7 - 취소한 선점에 반환을 다시 실행해도 새 주인의 좌석은 활성이고 원래 좌석은 이력으로 남는다`() {
        val train = newTrain()
        val first = "user-" + UUID.randomUUID()
        val second = "user-" + UUID.randomUUID()
        clock.now = Instant.parse("2026-12-01T10:00:00Z")
        val firstHold = assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(first, train.id!!, listOf("A1"), "first-key")),
        ).hold
        assertIs<HoldCancellation.Cancelled>(service.cancelHold(first, firstHold.id))
        val secondHold = assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(second, train.id!!, listOf("A1"), "second-key")),
        ).hold

        // 취소된 선점을 다시 취소하면 전이가 NoChange라 반환에 닿지 않는다. 그래서 운영의 반환 경로를 직접 부른다.
        // 운영과 같게 이전 선점 행을 먼저 잠근 뒤 반환한다. 이 구간만 애플리케이션의 트랜잭션 관리자로 감싸고, 끝나면 커밋된다.
        TransactionTemplate(transactionManager).executeWithoutResult {
            holds.findByIdForUpdate(firstHold.id)
            holdSeats.release(firstHold.id)
        }

        // 잔여 수가 우연히 맞아도 잘못된 반환을 잡도록 연결 행의 존재와 활성 여부를 직접 읽는다.
        val expectedLinks = listOf(Link(firstHold.id, active = false), Link(secondHold.id, active = true))
        assertEquals(expectedLinks, linksOfA1(train))
        assertEquals(listOf("A1"), holdSeats.findSeatNumbers(firstHold.id).map { it.toString() })
        assertEquals(9, availableSeats(train))

        // 원래 요청 키의 재전송은 보존된 이력을 읽어 기존 CANCELLED 선점을 돌려준다. 새 주인의 연결은 그대로다.
        val resent =
            assertIs<HoldCreation.Existing>(
                service.createHold(CreateHoldCommand(first, train.id!!, listOf("A1"), "first-key")),
            )
        assertEquals(firstHold.id, resent.hold.id)
        assertEquals(HoldStatus.CANCELLED, resent.hold.status)
        assertEquals(listOf("A1"), resent.hold.seats.map { it.toString() })
        assertEquals(expectedLinks, linksOfA1(train))
    }

    private fun newTrain(): Train =
        saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS.take(10), unitPrice = 30_000, firstClassUnitPrice = 50_000)

    private fun createHold(train: Train, userId: String, seats: List<String>, at: String): HoldResult {
        clock.now = Instant.parse(at)
        val key = "key-" + UUID.randomUUID()
        return assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(userId, train.id!!, seats, key)),
        ).hold
    }

    private fun reload(hold: HoldResult): Hold = holds.findById(hold.id).orElseThrow()

    private fun availableSeats(train: Train): Int = trainQueries.getAvailableSeats(train.id!!)!!

    data class Link(val holdId: Long, val active: Boolean)

    private fun linksOfA1(train: Train): List<Link> = jdbc.query(
        """
			select hs.hold_id, hs.active from hold_seat hs join seat s on s.id = hs.seat_id
			where s.train_id = ? and s.car = 'A' and s.no = 1 order by hs.hold_id
        """.trimIndent(),
        { row, _ -> Link(row.getLong("hold_id"), row.getBoolean("active")) },
        train.id!!,
    )
}
