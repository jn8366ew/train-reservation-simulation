package com.example.trainreservation.train.web

import com.example.trainreservation.common.web.REQUEST_KEY_HEADER
import com.example.trainreservation.common.web.USER_ID_HEADER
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
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.util.UUID

// 잔여 좌석 조회의 HTTP 계약을 실제 빈과 DB를 이은 경로로 고정한다. 바꿔 끼울 자리(ADR 0010)를 넣기 전에 만든다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest
@AutoConfigureMockMvc
class AvailableSeatsTest {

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
    fun `2절 잔여 좌석 조회, 16절 - 있는 열차는 200과 열차 ID, 판매 가능 수량을 돌려준다`() {
        val train =
            saveTrainWithSeats(
                trains,
                jdbc,
                ALL_SEAT_NUMBERS.take(10),
                unitPrice = 30_000,
                firstClassUnitPrice = 50_000,
            )
        // 판매 가능 수량이 총 좌석과 달라야 어느 값을 돌려주는지 가릴 수 있다.
        mvc.post("/trains/${train.id}/holds") {
            header(USER_ID_HEADER, "user-" + UUID.randomUUID())
            header(REQUEST_KEY_HEADER, "key-" + UUID.randomUUID())
            contentType = MediaType.APPLICATION_JSON
            content = """{"seats": ["A1", "A2", "A3"]}"""
        }.andExpect { status { isCreated() } }

        mvc.get("/trains/${train.id}").andExpect {
            status { isOk() }
            content { json("""{"trainId": ${train.id}, "availableSeats": 7}""", JsonCompareMode.STRICT) }
        }
    }

    @Test
    fun `2절 잔여 좌석 조회, 16절 404 - 없는 열차는 404와 TRAIN_NOT_FOUND를 돌려준다`() {
        mvc.get("/trains/${Long.MAX_VALUE}").andExpect {
            status { isNotFound() }
            content { json("""{"code": "TRAIN_NOT_FOUND"}""", JsonCompareMode.STRICT) }
        }
    }
}
