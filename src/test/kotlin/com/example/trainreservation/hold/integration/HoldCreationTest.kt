package com.example.trainreservation.hold.integration

import com.example.trainreservation.hold.domain.Hold
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldRejection
import com.example.trainreservation.hold.repository.HoldRepository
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs

// 테스트 메서드의 트랜잭션 롤백에 의존하지 않는다(작업 규칙 6절). 테스트마다 전용 열차와 사용자를 만든다.
// 1인 한도는 4석(명세 13절)이고, "한 자리만 더 잡을 수 있는 사용자"는 같은 열차에 3석을 가진 사용자다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class HoldCreationTest {

    @Autowired
    lateinit var service: HoldCommandService

    @Autowired
    lateinit var trains: TrainRepository

    @Autowired
    lateinit var holds: HoldRepository

    @Autowired
    lateinit var trainQueries: TrainQueryService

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
    fun `H1 선점 생성 - 요청한 좌석의 연결을 활성으로 만들고 금액과 만료 시각을 정한다`() {
        val train = newTrain(TEN_SEATS)
        clock.now = Instant.parse("2026-12-01T10:00:00Z")

        val result =
            assertIs<HoldCreation.Created>(
                service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2"), "k1")),
            )

        // 결과에는 좌석 수가 없어 저장된 선점을 읽어 확인한다.
        val hold = holds.findById(result.hold.id).orElseThrow()
        assertEquals(listOf("A1", "A2"), result.hold.seats.map { it.toString() })
        assertEquals(HoldStatus.ACTIVE, hold.status)
        assertEquals(2, hold.seats)
        // 특등 A1·A2의 금액: 특등 단가 50,000원 × 2석 = 100,000원(명세 13절).
        assertEquals(100_000, hold.amount)
        assertEquals(Instant.parse("2026-12-01T10:05:00Z"), hold.expiresAt)
        assertEquals(listOf(true, true), links(train, "A1", "A2").map { it.active })
        assertEquals(8, availableSeats(train))
    }

    @ParameterizedTest(name = "16절 좌석 목록, 8절 판정 1 형식 - {0}")
    @MethodSource("invalidSeatLists")
    fun `16절 좌석 목록, 8절 판정 1 형식 - 형식에 맞지 않는 좌석 목록은 INVALID_SEATS로 거절하고 아무것도 남기지 않는다`(case: InvalidSeats) {
        val train = newTrain(TEN_SEATS)

        val result = service.createHold(CreateHoldCommand(user, train.id!!, case.seats, "k1"))

        assertEquals(HoldCreation.Rejected(HoldRejection.INVALID_SEATS), result)
        assertEquals(0, holdsOf(user).size)
        assertEquals(10, availableSeats(train))
    }

    @Test
    fun `12절 거절 사유, 8절 판정 3 - 없는 열차로 선점을 요청하면 TRAIN_NOT_FOUND로 거절하고 선점을 만들지 않는다`() {
        // 쓰기 트랜잭션은 열차 없음을 판정하지 않는다. 읽기 단계의 판정이 틀리면 외래 키 오류가 그대로 던져진다.
        val missingTrainId = Long.MAX_VALUE

        val result = service.createHold(CreateHoldCommand(user, missingTrainId, listOf("A1"), "k1"))

        assertEquals(HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND), result)
        assertEquals(0, holdsOf(user).size)
    }

    @Test
    fun `12절 거절 사유 1 형식 - 한 자리만 더 잡을 수 있는 사용자가 형식에 맞지 않는 좌석 목록 A1과 A99를 요청하면 INVALID_SEATS다`() {
        val train = newTrain(TEN_SEATS)
        val existing = assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(user, train.id!!, listOf("A7", "A8", "A9"), "k1")),
        ).hold

        // 2석은 한도도 넘지만, 형식(1번)을 한도(5번)보다 먼저 본다.
        val result = service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A99"), "k2"))

        assertEquals(HoldCreation.Rejected(HoldRejection.INVALID_SEATS), result)
        assertEquals(null, holds.findByUserIdAndRequestKey(user, "k2"))
        assertEquals(
            listOf("A7", "A8", "A9").map { Link(it, existing.id, active = true) },
            links(train, "A7", "A8", "A9"),
        )
        assertEquals(emptyList(), links(train, "A1").filter { it.active })
        assertEquals(7, availableSeats(train))
    }

    @Test
    fun `12절 거절 사유 4 좌석 존재 - 한 자리만 더 잡을 수 있는 사용자가 그 열차에 없는 좌석을 포함해 요청하면 INVALID_SEATS다`() {
        val train = newTrain(listOf("A1", "A2", "A3", "F1"))
        assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2", "A3"), "k1")),
        )

        // 2석은 한도를 넘지만, 좌석 존재(4번)를 한도(5번)보다 먼저 본다.
        val result = service.createHold(CreateHoldCommand(user, train.id!!, listOf("F1", "F2"), "k2"))

        assertEquals(HoldCreation.Rejected(HoldRejection.INVALID_SEATS), result)
        assertEquals(1, holdsOf(user).size)
        assertEquals(emptyList(), links(train, "F1"))
    }

    @Test
    fun `12절 거절 사유 5 1인 한도 - 한 자리만 더 잡을 수 있는 사용자가 남이 선점한 좌석을 포함해 두 좌석을 요청하면 USER_LIMIT_EXCEEDED다`() {
        val train = newTrain(TEN_SEATS)
        assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2", "A3"), "k1")),
        )
        assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(otherUser(), train.id!!, listOf("A5"), "k1")),
        )

        val result = service.createHold(CreateHoldCommand(user, train.id!!, listOf("A4", "A5"), "k2"))

        assertEquals(HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED), result)
        assertEquals(1, holdsOf(user).size)
        assertEquals(emptyList(), links(train, "A4"))
    }

    @Test
    fun `12절 거절 사유 5 1인 한도 - 한 자리만 더 잡을 수 있는 사용자가 빈 좌석 둘을 요청하면 USER_LIMIT_EXCEEDED다`() {
        val train = newTrain(TEN_SEATS)
        assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2", "A3"), "k1")),
        )

        val result = service.createHold(CreateHoldCommand(user, train.id!!, listOf("A4", "A6"), "k2"))

        assertEquals(HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED), result)
        assertEquals(1, holdsOf(user).size)
        assertEquals(7, availableSeats(train))
    }

    @Test
    fun `12절 거절 사유 6 점유 - 한 자리만 더 잡을 수 있는 사용자가 남이 선점한 좌석 하나를 요청하면 SEAT_TAKEN이다`() {
        val train = newTrain(TEN_SEATS)
        assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2", "A3"), "k1")),
        )
        assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(otherUser(), train.id!!, listOf("A4"), "k1")),
        )

        val result = service.createHold(CreateHoldCommand(user, train.id!!, listOf("A4"), "k2"))

        assertEquals(HoldCreation.Rejected(HoldRejection.SEAT_TAKEN), result)
        assertEquals(1, holdsOf(user).size)
    }

    @Test
    fun `H1 조건 불충족, 8절 전부 아니면 전무, 12절 부분 점유 없음 - 요청 좌석 일부가 점유돼 있으면 SEAT_TAKEN이고 선점도 연결도 남기지 않는다`() {
        val train = newTrain(TEN_SEATS)
        val owner = otherUser()
        val ownerHold = assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(owner, train.id!!, listOf("A5"), "k1")),
        ).hold

        // A4의 연결은 들어가고 A5는 건너뛰어 행 수가 1 ≠ 2가 된다. 선점 저장과 A4의 연결이 함께 롤백되어야 한다.
        val result = service.createHold(CreateHoldCommand(user, train.id!!, listOf("A4", "A5"), "k1"))

        assertEquals(HoldCreation.Rejected(HoldRejection.SEAT_TAKEN), result)
        assertEquals(0, holdsOf(user).size)
        // 잔여 수가 우연히 맞아도 부분 점유를 잡도록 연결 행을 직접 읽는다.
        assertEquals(emptyList(), links(train, "A4"))
        assertEquals(listOf(Link("A5", ownerHold.id, active = true)), links(train, "A5"))
        assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(otherUser(), train.id!!, listOf("A4"), "k1")),
        )
    }

    @Test
    fun `12절 요청 식별 - 같은 요청 키로 좌석의 순서만 다른 요청을 다시 보내면 같은 선점을 돌려준다`() {
        val train = newTrain(TEN_SEATS)
        val first = assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2"), "k1")),
        ).hold

        val second = service.createHold(CreateHoldCommand(user, train.id!!, listOf("A2", "A1"), "k1"))

        assertEquals(first.id, assertIs<HoldCreation.Existing>(second).hold.id)
        assertEquals(1, holdsOf(user).size)
        assertEquals(2, links(train, "A1", "A2").size)
        assertEquals(8, availableSeats(train))
    }

    @Test
    fun `12절 요청 식별 - 같은 요청 키에 좌석 집합이 다른 요청이 오면 REQUEST_KEY_CONFLICT로 거절한다`() {
        val train = newTrain(TEN_SEATS)
        assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2"), "k1")),
        )

        val result = service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A3"), "k1"))

        assertEquals(HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT), result)
        assertEquals(1, holdsOf(user).size)
        assertEquals(emptyList(), links(train, "A3"))
    }

    // 요청 키 판정이 점유 판정보다 앞이라 SEAT_TAKEN이 아니라 요청 키 충돌이다(명세 8절).
    // 좌석 방식은 저장이 한도·점유 검사보다 앞이다. 그래서 읽기 단계의 기존 선점 조회를 열차로 좁히는 변형이 있어도
    // 저장에서 고유 제약 위반이 나고 HoldService가 findExisting으로 같은 판정을 낸다. 이 테스트는 그 변형을 잡지 못한다.
    @Test
    fun `12절 요청 식별, 거절 사유 - 좌석이 점유된 다른 열차에 같은 요청 키로 요청하면 요청 키 충돌로 거절한다`() {
        val trainA = newTrain(TEN_SEATS)
        val trainB = newTrain(listOf("A1"))
        assertIs<HoldCreation.Created>(service.createHold(CreateHoldCommand(user, trainA.id!!, listOf("A1"), "k1")))
        assertIs<HoldCreation.Created>(
            service.createHold(CreateHoldCommand(otherUser(), trainB.id!!, listOf("A1"), "k1")),
        )

        val result = service.createHold(CreateHoldCommand(user, trainB.id!!, listOf("A1"), "k1"))

        assertEquals(HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT), result)
        assertEquals(listOf(trainA.id), holdsOf(user).map { it.trainId })
        assertEquals(9, availableSeats(trainA))
        assertEquals(0, availableSeats(trainB))
    }

    private fun newTrain(seatNumbers: List<String>): Train =
        saveTrainWithSeats(trains, jdbc, seatNumbers, unitPrice = 30_000, firstClassUnitPrice = 50_000)

    private fun otherUser(): String = "user-" + UUID.randomUUID()

    private fun availableSeats(train: Train): Int = trainQueries.getAvailableSeats(train.id!!)!!

    private fun holdsOf(userId: String): List<Hold> = holds.findAll().filter { it.userId == userId }

    data class Link(val seat: String, val holdId: Long, val active: Boolean)

    // 그 열차의 해당 좌석에 걸린 연결 행 전부(활성·비활성). 좌석 번호, 선점 id 순이다.
    private fun links(train: Train, vararg seats: String): List<Link> = jdbc.query(
        """
			select s.car || s.no as seat, hs.hold_id, hs.active from hold_seat hs join seat s on s.id = hs.seat_id
			where s.train_id = ? and s.car || s.no in (${seats.joinToString { "?" }})
			order by s.car, s.no, hs.hold_id
        """.trimIndent(),
        { row, _ -> Link(row.getString("seat"), row.getLong("hold_id"), row.getBoolean("active")) },
        train.id!!,
        *seats,
    )

    data class InvalidSeats(val name: String, val seats: List<String?>) {
        override fun toString() = name
    }

    companion object {
        // A1~A10
        private val TEN_SEATS = ALL_SEAT_NUMBERS.take(10)

        // 마지막 둘은 12절 거절 사유 표의 1행과, 문자열이 아닌 원소의 대표값(null, 로드맵)이다.
        @JvmStatic
        fun invalidSeatLists() = listOf(
            InvalidSeats("빈 목록", emptyList()),
            InvalidSeats("같은 좌석의 중복 [A1, A1]", listOf("A1", "A1")),
            InvalidSeats("소문자 호차 [a1]", listOf("a1")),
            InvalidSeats("앞자리 0 [A01]", listOf("A01")),
            InvalidSeats("번호 범위 밖 [A1, A99]", listOf("A1", "A99")),
            InvalidSeats("문자열이 아닌 원소 [null]", listOf(null)),
        )
    }
}
