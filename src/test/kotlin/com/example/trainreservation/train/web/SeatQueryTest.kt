package com.example.trainreservation.train.web

import com.example.trainreservation.common.web.REQUEST_KEY_HEADER
import com.example.trainreservation.common.web.USER_ID_HEADER
import com.example.trainreservation.support.clock.TestClock
import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.container.TestcontainersConfiguration
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.domain.Train
import com.example.trainreservation.train.repository.TrainRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

// 좌석 조회를 컨트롤러·응답 대응·조회 쿼리를 이은 HTTP 경로로 확인한다. 좌석의 점유는 선점 생성·취소 경로로 만든다.
// 본문은 STRICT로 비교한다. 점유자나 결제 상태 같은 필드가 응답에 끼면 실패한다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest
@AutoConfigureMockMvc
class SeatQueryTest {

    @Autowired
    lateinit var mvc: MockMvc

    @Autowired
    lateinit var trains: TrainRepository

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var invariants: InvariantCheck

    @Autowired
    lateinit var clock: TestClock

    @Autowired
    lateinit var jsonMapper: JsonMapper

    private val owner = "user-" + UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        clock.now = Instant.parse("2026-12-01T10:00:00Z")
    }

    @AfterEach
    fun tearDown() {
        invariants.assertAll()
    }

    @Test
    fun `12절 조회 1행, 16절 - 좌석 A1을 선점한 뒤 X-User-Id 없이 좌석 조회를 하면 A1만 UNAVAILABLE이다`() {
        val train = newTrain()
        createHold(train, listOf("A1"))

        mvc.get("/trains/${train.id}/seats").andExpect {
            status { isOk() }
            content { json(seatsJson(train, unavailable = setOf("A1")), JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `12절 조회 2행 - 그 선점을 취소한 뒤 좌석 조회를 하면 A1이 다시 AVAILABLE이다`() {
        val train = newTrain()
        val holdId = createHold(train, listOf("A1"))
        mvc.post("/holds/$holdId/cancel") { header(USER_ID_HEADER, owner) }.andExpect { status { isOk() } }

        mvc.get("/trains/${train.id}/seats").andExpect {
            status { isOk() }
            content { json(seatsJson(train, unavailable = emptySet()), JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `16절 404 - 없는 열차의 좌석 조회는 404와 TRAIN_NOT_FOUND다`() {
        mvc.get("/trains/${Long.MAX_VALUE}/seats").andExpect {
            status { isNotFound() }
            content { json("""{"code": "TRAIN_NOT_FOUND"}""", JsonCompareMode.STRICT) }
        }
    }

    // A10을 넣어 좌석 순서가 숫자 순(A2가 A10보다 앞)인지 본다. A~E호차는 특등, F~T호차는 일반이다(명세 1절).
    private fun newTrain(): Train = saveTrainWithSeats(
        trains,
        jdbc,
        listOf("A1", "A2", "A3", "A4", "A10", "F1", "F2", "F3", "F4", "F5"),
        unitPrice = STANDARD_UNIT_PRICE,
        firstClassUnitPrice = FIRST_CLASS_UNIT_PRICE,
    )

    // 선점 ID를 돌려준다.
    private fun createHold(train: Train, seats: List<String>): Long {
        val body = mvc.post("/trains/${train.id}/holds") {
            header(USER_ID_HEADER, owner)
            header(REQUEST_KEY_HEADER, "key-" + UUID.randomUUID())
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("seats" to seats))
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        return jsonMapper.readTree(body).get("holdId").asLong()
    }

    // 기대 본문은 명세에서 계산한다. 가격은 좌석 등급의 단가다(A호차 특등 50,000원, F호차 일반 30,000원, 명세 13절). 순서는 호차 → 번호의 숫자 오름차순이다.
    private fun seatsJson(train: Train, unavailable: Set<String>): String {
        val seats = listOf("A1", "A2", "A3", "A4", "A10", "F1", "F2", "F3", "F4", "F5").joinToString(", ") { seat ->
            val grade = if (seat.startsWith("A")) "FIRST" else "STANDARD"
            val price = if (seat.startsWith("A")) FIRST_CLASS_UNIT_PRICE else STANDARD_UNIT_PRICE
            val status = if (seat in unavailable) "UNAVAILABLE" else "AVAILABLE"
            """{"seat": "$seat", "grade": "$grade", "price": $price, "status": "$status"}"""
        }
        return """{"trainId": ${train.id}, "seats": [$seats]}"""
    }

    companion object {
        // 명세 13절 등급별 단가.
        private const val STANDARD_UNIT_PRICE = 30_000L
        private const val FIRST_CLASS_UNIT_PRICE = 50_000L
    }
}
