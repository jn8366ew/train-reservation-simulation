package com.example.trainreservation.hold.web

import com.example.trainreservation.common.web.REQUEST_KEY_HEADER
import com.example.trainreservation.common.web.USER_ID_HEADER
import com.example.trainreservation.hold.scheduler.HoldExpirationJob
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

// 선점 단건 조회를 컨트롤러·응답 대응·조회 쿼리를 이은 HTTP 경로로 확인한다.
// 본문은 STRICT로 비교한다. 점유자나 결제 상태 같은 필드가 응답에 끼면 실패한다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest
@AutoConfigureMockMvc
class HoldQueryTest {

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
    lateinit var expirationJob: HoldExpirationJob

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
    fun `12절 조회 3행, 16절 - 선점의 주인이 단건 조회를 하면 선점 생성의 성공 응답과 같은 항목을 준다`() {
        // 마이크로초 아래 자릿수가 있는 시각. 만료 시각은 생성 때 한 번 정하므로(ADR 0002 결정 2)
        // 생성·재전송·단건 조회가 같은 값을 줘야 한다. DB 해상도(1µs) 아래 자릿수가 응답마다 달라지면 실패한다.
        clock.now = Instant.parse("2026-12-01T10:00:00.645379200Z")
        val train = newTrain()
        val created = createHold(train = train, seats = listOf("A1", "F1"))

        // 같은 요청 키의 재전송은 같은 선점의 응답을 준다(명세 16절: 첫 응답과 같은 코드).
        mvc.post("/trains/${train.id}/holds") {
            header(USER_ID_HEADER, owner)
            header(REQUEST_KEY_HEADER, created.requestKey)
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("seats" to listOf("A1", "F1")))
        }.andExpect {
            status { isCreated() }
            content { json(created.body, JsonCompareMode.STRICT) }
        }

        mvc.get("/holds/${created.holdId}") { header(USER_ID_HEADER, owner) }.andExpect {
            status { isOk() }
            content { json(created.body, JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `12절 조회 4행 - 주인이 취소된 선점의 단건 조회를 하면 원래 좌석과 저장된 금액을 주며 상태는 CANCELLED다`() {
        val train = newTrain()
        val created = createHold(train, listOf("A1", "F1"))
        mvc.post("/holds/${created.holdId}/cancel") { header(USER_ID_HEADER, owner) }.andExpect { status { isOk() } }

        mvc.get("/holds/${created.holdId}") { header(USER_ID_HEADER, owner) }.andExpect {
            status { isOk() }
            content { json(holdJson(train, created, "CANCELLED"), JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `12절 조회 5행 - 주인이 만료된 선점의 단건 조회를 하면 원래 좌석과 저장된 금액을 주며 상태는 EXPIRED다`() {
        val train = newTrain()
        val created = createHold(train, listOf("A1", "F1"))
        // 명세 13절 예시값: 선점 유지 시간 5분. 판정 시각이 만료 시각과 같으면 만료한다(명세 7절).
        clock.now = Instant.parse("2026-12-01T10:05:00Z")
        expirationJob.run()

        mvc.get("/holds/${created.holdId}") { header(USER_ID_HEADER, owner) }.andExpect {
            status { isOk() }
            content { json(holdJson(train, created, "EXPIRED"), JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `4절 허용하지 않는 것, 16절 404 - 다른 사용자의 선점 단건 조회는 404와 HOLD_NOT_FOUND다`() {
        val created = createHold(newTrain(), listOf("A1"))

        mvc.get("/holds/${created.holdId}") { header(USER_ID_HEADER, "user-" + UUID.randomUUID()) }.andExpect {
            status { isNotFound() }
            content { json("""{"code": "HOLD_NOT_FOUND"}""", JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `16절 404 - 없는 선점의 단건 조회는 404와 HOLD_NOT_FOUND다`() {
        mvc.get("/holds/${Long.MAX_VALUE}") { header(USER_ID_HEADER, owner) }.andExpect {
            status { isNotFound() }
            content { json("""{"code": "HOLD_NOT_FOUND"}""", JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `16절 헤더 - X-User-Id가 없는 선점 단건 조회는 400과 MISSING_USER_ID다`() {
        val created = createHold(newTrain(), listOf("A1"))

        mvc.get("/holds/${created.holdId}").andExpect {
            status { isBadRequest() }
            content { json("""{"code": "MISSING_USER_ID"}""", JsonCompareMode.STRICT) }
        }
    }

    private class Created(val holdId: Long, val body: String, val expiresAt: String, val requestKey: String)

    // A10을 넣어 좌석 순서가 숫자 순(A2가 A10보다 앞)인지 본다. A~E호차는 특등, F~T호차는 일반이다(명세 1절).
    private fun newTrain(): Train = saveTrainWithSeats(
        trains,
        jdbc,
        listOf("A1", "A2", "A3", "A4", "A10", "F1", "F2", "F3", "F4", "F5"),
        unitPrice = STANDARD_UNIT_PRICE,
        firstClassUnitPrice = FIRST_CLASS_UNIT_PRICE,
    )

    private fun createHold(train: Train, seats: List<String>): Created {
        val requestKey = "key-" + UUID.randomUUID()
        val body = mvc.post("/trains/${train.id}/holds") {
            header(USER_ID_HEADER, owner)
            header(REQUEST_KEY_HEADER, requestKey)
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("seats" to seats))
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val node = jsonMapper.readTree(body)
        return Created(node.get("holdId").asLong(), body, node.get("expiresAt").asString(), requestKey)
    }

    // 좌석 A1·F1의 선점. 금액은 두 좌석의 등급별 단가 합(특등 50,000원 + 일반 30,000원 = 80,000원, 명세 13절)이고 생성 때 저장된 값이다.
    private fun holdJson(train: Train, created: Created, status: String): String =
        """
		{"holdId": ${created.holdId}, "trainId": ${train.id}, "seats": ["A1", "F1"], "amount": ${FIRST_CLASS_UNIT_PRICE + STANDARD_UNIT_PRICE},
		 "status": "$status", "expiresAt": "${created.expiresAt}"}
        """.trimIndent()

    companion object {
        // 명세 13절 등급별 단가.
        private const val STANDARD_UNIT_PRICE = 30_000L
        private const val FIRST_CLASS_UNIT_PRICE = 50_000L
    }
}
