package com.example.trainreservation.hold.web

import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.container.TestcontainersConfiguration
import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.repository.TrainRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import java.util.UUID
import kotlin.test.assertEquals

// 헤더 누락과 읽을 수 없는 좌석 목록은 서비스에 닿기 전에 거절되어야 하므로 저장된 선점이 없는지 DB에서 확인한다.
@Import(
    TestcontainersConfiguration::class,
    TestClockConfiguration::class,
    InvariantCheck::class,
)
@SpringBootTest
@AutoConfigureMockMvc
class MissingHeaderTest {

    @Autowired
    lateinit var mvc: MockMvc

    @Autowired
    lateinit var trains: TrainRepository

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var invariants: InvariantCheck

    @AfterEach
    fun tearDown() {
        invariants.assertAll()
    }

    @Test
    fun `5절·16절 사용자 ID나 요청 키가 없는 선점 생성은 400과 사유 코드로 거절한다`() {
        val train =
            saveTrainWithSeats(
                trains,
                jdbc,
                ALL_SEAT_NUMBERS.take(10),
                unitPrice = 30_000,
                firstClassUnitPrice = 50_000,
            )

        mvc.post("/trains/${train.id}/holds") {
            header("Idempotency-Key", "key-" + UUID.randomUUID())
            contentType = MediaType.APPLICATION_JSON
            content = """{"seats": ["A1", "A2"]}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("MISSING_USER_ID") }
        }

        mvc.post("/trains/${train.id}/holds") {
            header("X-User-Id", "user-" + UUID.randomUUID())
            contentType = MediaType.APPLICATION_JSON
            content = """{"seats": ["A1", "A2"]}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("MISSING_REQUEST_KEY") }
        }

        val holds = jdbc.queryForObject("select count(*) from hold where train_id = ?", Int::class.java, train.id)
        assertEquals(0, holds)
    }

    // 배열이 아닌 값과 누락은 본문을 읽는 단계에서만 생긴다. [null]은 서비스 테스트의 대표 입력을 JSON 역직렬화부터 오류 응답까지의 경로로 다시 본다.
    @Test
    fun `16절 좌석 목록 - 배열이 아닌 값, 누락, 문자열이 아닌 원소는 400 INVALID_SEATS로 거절한다`() {
        val train =
            saveTrainWithSeats(
                trains,
                jdbc,
                ALL_SEAT_NUMBERS.take(10),
                unitPrice = 30_000,
                firstClassUnitPrice = 50_000,
            )

        for (body in listOf("""{"seats": 3}""", """{}""", """{"seats": [null]}""")) {
            mvc.post("/trains/${train.id}/holds") {
                header("X-User-Id", "user-" + UUID.randomUUID())
                header("Idempotency-Key", "key-" + UUID.randomUUID())
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_SEATS") }
            }
        }

        val holds = jdbc.queryForObject("select count(*) from hold where train_id = ?", Int::class.java, train.id)
        assertEquals(0, holds)
    }
}
