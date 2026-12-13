package com.example.trainreservation.hold.concurrency

import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCancellation
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldRejection
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.concurrency.runConcurrently
import com.example.trainreservation.support.container.TestcontainersConfiguration
import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.domain.Train
import com.example.trainreservation.train.repository.TrainRepository
import com.example.trainreservation.train.service.TrainQueryService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.RepeatedTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.SQLException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

// 설정값(좌석 수, 요청 수, 반복 수)은 실험 2 문서 3~4절의 값이다.
// 판정은 DB에 남은 값과 공용 검사로 한다. 같은 요청 키 상황만 "모든 응답이 같은 선점"을 위해 응답을 본다.
// 반복마다 전용 열차와 사용자 ID를 새로 만든다. 테스트 메서드의 트랜잭션 롤백에 의존하지 않는다.
// 좌석 경합(C1~C4)과 생성·취소 경합(C5)의 설정은 실험 10 문서 3절의 값이다. 서로 다른 사용자만 쓴다.
// 같은 사용자의 요청은 사용자·열차 권고 락이 먼저 직렬화해서 좌석 경합을 시험하지 못한다(명세 12절 "선점 경합" 머리말).
// 좌석 경합의 단언은 그 반복의 응답·열차·사용자만 본다. 보호 장치를 뺀 변형에서 실패 횟수를 공용 검사와 따로 세기 위해서다(실험 10 문서 4절).
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest
class ConcurrentHoldTest {

    @Autowired
    lateinit var service: HoldCommandService

    @Autowired
    lateinit var trains: TrainRepository

    @Autowired
    lateinit var trainQueries: TrainQueryService

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var invariants: InvariantCheck

    @AfterEach
    fun checkInvariants() = invariants.assertAll()

    @RepeatedTest(20)
    fun `12절 같은 사용자의 동시 선점, I2 - 한 사용자의 동시 선점이 한도를 넘지 않는다`() {
        val train = newTrain()
        val user = "user-" + UUID.randomUUID()

        // 요청마다 서로 다른 두 좌석(A1·A2, A3·A4, …)이라 점유가 끼지 않는다. 거절은 한도에서만 나온다.
        val results = runConcurrently(
            (1..8).map { i ->
                {
                    service.createHold(
                        CreateHoldCommand(user, train.id!!, listOf("A${2 * i - 1}", "A${2 * i}"), "key-$i"),
                    )
                }
            },
        )

        val summary = summarize(results)
        assertNoExceptions(results, summary)
        assertEquals(
            2,
            count(
                "select count(*) from hold where train_id = ? and user_id = ? and status = 'ACTIVE'",
                train.id!!,
                user,
            ),
            summary,
        )
        assertEquals(96, availableSeats(train), summary)
    }

    @RepeatedTest(20)
    fun `12절 같은 요청 키의 동시 요청, 5절, I9 - 선점은 한 건이고 모든 응답이 같은 선점을 돌려준다`() {
        val train = newTrain()
        val user = "user-" + UUID.randomUUID()

        val results = runConcurrently(
            (1..8).map {
                { service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2", "A3"), "key-1")) }
            },
        )

        val summary = summarize(results)
        assertEquals(
            1,
            count("select count(*) from hold where user_id = ? and request_key = ?", user, "key-1"),
            summary,
        )
        assertEquals(97, availableSeats(train), summary)
        val holdIds = results.map { result ->
            when (val creation = result.getOrNull()) {
                is HoldCreation.Created -> creation.hold.id
                is HoldCreation.Existing -> creation.hold.id
                is HoldCreation.Rejected, null -> null
            }
        }
        assertTrue(holdIds.none { it == null } && holdIds.toSet().size == 1, "모든 응답이 같은 선점이어야 한다: $summary")
        assertNoExceptions(results, summary)
    }

    @RepeatedTest(20)
    fun `12절 같은 좌석 동시 요청, I1 (나) - 서로 다른 사용자 8명 가운데 하나만 성공하고 A1의 활성 연결은 그 선점의 것이다`() {
        val train = newSeatTrain()

        val results =
            runConcurrently(
                (1..8).map {
                    newUser()
                }.map { user -> { service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1"), "key-1")) } },
            )

        val summary = summarize(results)
        assertNoExceptions(results, summary)
        assertEquals(1, results.count { it.getOrNull() is HoldCreation.Created }, summary)
        assertEquals(7, results.count { it.getOrNull() == SEAT_TAKEN }, summary)
        val winner = createdHoldIds(results).single()
        assertEquals(1, count("select count(*) from hold where train_id = ?", train.id!!), summary)
        assertEquals(listOf(winner), activeHoldIds(train, "A1"), summary)
        assertEquals(9, availableSeats(train), summary)
    }

    @RepeatedTest(20)
    fun `12절 겹치는 좌석 집합, 8절 전부 아니면 전무 - 패자는 선점도 연결도 남기지 않고 패자 쪽에만 있던 좌석을 제3자가 잡는다`() {
        val train = newSeatTrain()
        val requests = listOf(newUser() to listOf("A1", "A2"), newUser() to listOf("A2", "A3"))

        val results =
            runConcurrently(
                requests.map { (user, seats) ->
                    { service.createHold(CreateHoldCommand(user, train.id!!, seats, "key-1")) }
                },
            )

        val summary = summarize(results)
        val winner = assertOneWinner(train, requests, results, summary)
        assertEquals(8, availableSeats(train), summary)
        // 명세 12절은 [A1, A2]가 이긴 경우만 적었다. 을이 이긴 경우 A1은 같은 규칙을 반대쪽에 적용한 것이다(13-4b 작업 지시 4절 1).
        val loserOnlySeat = if (winner == 0) "A3" else "A1"
        val third = service.createHold(CreateHoldCommand(newUser(), train.id!!, listOf(loserOnlySeat), "key-1"))
        assertTrue(third is HoldCreation.Created, "제3자가 $loserOnlySeat 을 잡지 못했다: ${describe(third)} / $summary")
    }

    @RepeatedTest(20)
    fun `12절 같은 집합에 다른 순서, 8절 좌석 id 오름차순 - 하나만 성공하고 예외가 없다`() {
        val train = newSeatTrain()
        val requests = listOf(newUser() to listOf("A1", "A2"), newUser() to listOf("A2", "A1"))

        val results =
            runConcurrently(
                requests.map { (user, seats) ->
                    { service.createHold(CreateHoldCommand(user, train.id!!, seats, "key-1")) }
                },
            )

        val summary = summarize(results)
        assertOneWinner(train, requests, results, summary)
        assertEquals(8, availableSeats(train), summary)
    }

    @RepeatedTest(20)
    fun `12절 여러 사용자의 겹치는 좌석 집합, I1 (나)(다) - 고리 모양 요청에서 2~3건이 성공하고 좌석마다 활성 연결은 하나 이하다`() {
        val train = newSeatTrain()
        // 사용자 i(1~10)는 A(i), A(i+1), A(i+2)이고 10을 넘으면 1로 돌아간다. 사용자 9·10의 요청은 좌석 번호 순이 아니다.
        val requests = (1..10).map { i -> newUser() to (0..2).map { k -> "A${(i - 1 + k) % 10 + 1}" } }

        val results =
            runConcurrently(
                requests.map { (user, seats) ->
                    { service.createHold(CreateHoldCommand(user, train.id!!, seats, "key-1")) }
                },
            )

        val summary = summarize(results)
        assertNoExceptions(results, summary)
        // 이중 점유는 좌석별 활성 연결 수로 판정한다. 잔여 수 등식은 중복 행이 있어도 성립할 수 있어 독립 근거가 아니다.
        assertEquals(emptyList<String>(), seatsWithManyActiveLinks(train), summary)
        val created = results.count { it.getOrNull() is HoldCreation.Created }
        assertEquals(10, created + results.count { it.getOrNull() == SEAT_TAKEN }, "거절은 모두 SEAT_TAKEN이어야 한다: $summary")
        // 하한 2: 한 승자와 겹치는 요청은 자기 자신을 포함해 5건이다. 나머지 5건이 거절되려면 다른 승자가 있어야 한다.
        // 상한 3: 10석에서 서로 겹치지 않는 연속 3석 집합은 최대 3개다.
        assertTrue(created in 2..3, "성공 건수가 2~3이 아니다: $summary")
        val winnerSeats = requests.indices.filter {
            results[it].getOrNull() is HoldCreation.Created
        }.flatMap { requests[it].second }.toSet()
        requests.indices.filter { results[it].getOrNull() == SEAT_TAKEN }.forEach { loser ->
            assertTrue(
                requests[loser].second.any {
                    it in winnerSeats
                },
                "패자 ${requests[loser].second}가 어느 승자와도 겹치지 않는다: $summary",
            )
        }
        assertEquals(created, count("select count(*) from hold where train_id = ?", train.id!!), summary)
        assertEquals(3 * created, count(LINKS_OF_TRAIN, train.id!!), summary)
        assertEquals(3 * created, count("$LINKS_OF_TRAIN and hs.active", train.id!!), summary)
        assertEquals(10 - 3 * created, availableSeats(train), summary)
    }

    @RepeatedTest(20)
    fun `12절 선점 생성과 선점 취소, 8절 - 취소는 성공하고 새 선점은 0~1건이며 A1의 활성 연결 소유자가 응답과 같다`() {
        val train = newSeatTrain()
        val owner = newUser()
        val held = service.createHold(CreateHoldCommand(owner, train.id!!, listOf("A1"), "key-1"))
        val heldId = assertIs<HoldCreation.Created>(held).hold.id

        val cancel: () -> Any = { service.cancelHold(owner, heldId) }
        val creates = (1..7).map {
            newUser()
        }.map { user -> { service.createHold(CreateHoldCommand(user, train.id!!, listOf("A1"), "key-1")) } }
        val results = runConcurrently(listOf(cancel) + creates)

        val cancellation = results.first()
        val creations = results.drop(1).map { result -> result.map { it as HoldCreation } }
        val summary = "${summarize(creations)} 취소=${cancellation.fold({ it::class.simpleName }, ::describeException)}"
        assertNoExceptions(results, summary)
        assertTrue(cancellation.getOrNull() is HoldCancellation.Cancelled, summary)
        assertEquals(
            "CANCELLED",
            jdbc.queryForObject("select status from hold where id = ?", String::class.java, heldId),
            summary,
        )
        val created = createdHoldIds(creations)
        assertTrue(created.size <= 1, summary)
        assertEquals(7 - created.size, creations.count { it.getOrNull() == SEAT_TAKEN }, summary)
        assertEquals(
            listOf(false),
            jdbc.query("select active from hold_seat where hold_id = ?", { row, _ ->
                row.getBoolean(1)
            }, heldId),
            summary,
        )
        assertEquals(created, activeHoldIds(train, "A1"), summary)
        assertEquals(1 + created.size, count("select count(*) from hold where train_id = ?", train.id!!), summary)
        assertEquals(10 - created.size, availableSeats(train), summary)
        // 실험 10 문서 6절에 반복별 성공 건수를 옮기려고 남긴다. 단언이 아니다.
        println("C5 Created=${created.size}")
    }

    // 100석: A1~A50, B1~B50
    private fun newTrain(): Train =
        saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS.take(100), unitPrice = 30_000, firstClassUnitPrice = 50_000)

    // 10석: A1~A10
    private fun newSeatTrain(): Train =
        saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS.take(10), unitPrice = 30_000, firstClassUnitPrice = 50_000)

    private fun newUser(): String = "user-" + UUID.randomUUID()

    private fun availableSeats(train: Train): Int = trainQueries.getAvailableSeats(train.id!!)!!

    private fun count(sql: String, vararg args: Any): Int = jdbc.queryForObject(sql, Int::class.java, *args)!!

    private fun createdHoldIds(results: List<Result<HoldCreation>>): List<Long> =
        results.mapNotNull { (it.getOrNull() as? HoldCreation.Created)?.hold?.id }

    // 좌석 하나의 활성 연결이 속한 선점 id. 이중 점유면 둘 이상이다.
    private fun activeHoldIds(train: Train, seat: String): List<Long> = jdbc.query(
        "select hs.hold_id from hold_seat hs join seat s on s.id = hs.seat_id where s.train_id = ? and s.car || s.no = ? and hs.active order by hs.hold_id",
        { row, _ -> row.getLong(1) },
        train.id!!,
        seat,
    )

    private fun seatsWithManyActiveLinks(train: Train): List<String> = jdbc.query(
        "select s.car || s.no from hold_seat hs join seat s on s.id = hs.seat_id where s.train_id = ? and hs.active group by s.id, s.car, s.no having count(*) > 1",
        { row, _ -> row.getString(1) },
        train.id!!,
    )

    // 두 요청(C2, C3)에서 하나만 성공하고 패자가 흔적을 남기지 않았는지 본다. 승자의 요청 순번을 돌려준다.
    // 거절 응답에는 패자의 선점 id가 없으므로 패자의 사용자·열차·요청 키로 찾는다(13-4b 작업 지시 4절 1).
    private fun assertOneWinner(
        train: Train,
        requests: List<Pair<String, List<String>>>,
        results: List<Result<HoldCreation>>,
        summary: String,
    ): Int {
        assertNoExceptions(results, summary)
        assertEquals(1, results.count { it.getOrNull() is HoldCreation.Created }, summary)
        assertEquals(1, results.count { it.getOrNull() == SEAT_TAKEN }, summary)
        val winner = results.indexOfFirst { it.getOrNull() is HoldCreation.Created }
        val winnerHoldId = createdHoldIds(results).single()
        val loser = requests[1 - winner].first
        assertEquals(
            0,
            count(
                "select count(*) from hold where user_id = ? and train_id = ? and request_key = ?",
                loser,
                train.id!!,
                "key-1",
            ),
            summary,
        )
        val links = jdbc.query("select hs.hold_id, hs.active $LINKS_OF_TRAIN_FROM", { row, _ ->
            row.getLong(1) to
                row.getBoolean(2)
        }, train.id!!)
        assertEquals(listOf(winnerHoldId to true, winnerHoldId to true), links, summary)
        return winner
    }

    private fun assertNoExceptions(results: List<Result<*>>, summary: String) {
        val failures = results.mapNotNull { it.exceptionOrNull() }
        assertTrue(failures.isEmpty(), "워커 스레드 예외 ${failures.size}건: $summary\n첫 예외: ${failures.firstOrNull()}")
    }

    private fun describe(creation: HoldCreation): String = when (creation) {
        is HoldCreation.Created -> "Created(${creation.hold.seats})"
        is HoldCreation.Existing -> "Existing(${creation.hold.seats})"
        is HoldCreation.Rejected -> "Rejected(${creation.reason})"
    }

    // 실패 모양을 실험 문서 6절에 기록하려고 결과 종류별 건수를 단언 메시지에 싣는다.
    // 예외는 교착(40P01)과 그 밖의 예외로 나누고, 예외 클래스와 SQLState를 적는다. 서비스를 직접 부르므로 HTTP 응답 코드가 아니다.
    private fun summarize(results: List<Result<HoldCreation>>): String = results.groupingBy { result ->
        result.fold(
            onSuccess = { creation ->
                when (creation) {
                    is HoldCreation.Created -> "Created"
                    is HoldCreation.Existing -> "Existing"
                    is HoldCreation.Rejected -> "Rejected(${creation.reason})"
                }
            },
            onFailure = ::describeException,
        )
    }.eachCount().toString()

    private fun describeException(e: Throwable): String {
        val sqlState = generateSequence(e) {
            it.cause
        }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }
        val kind = if (sqlState == DEADLOCK) "교착" else "예외"
        return "$kind ${e::class.simpleName}[${sqlState ?: "SQLState 없음"}]"
    }

    private companion object {
        val SEAT_TAKEN = HoldCreation.Rejected(HoldRejection.SEAT_TAKEN)
        const val DEADLOCK = "40P01"

        // 그 열차의 좌석에 걸린 연결. 반환 뒤의 비활성 연결도 센다.
        const val LINKS_OF_TRAIN_FROM = "from hold_seat hs join seat s on s.id = hs.seat_id where s.train_id = ?"
        const val LINKS_OF_TRAIN = "select count(*) $LINKS_OF_TRAIN_FROM"
    }
}
