package com.example.trainreservation.train.integration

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
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import kotlin.test.assertEquals

// 시드(LocalSeedData)와 같은 호출로 열차를 만들어 좌석 구성을 DB에서 센다. 잘못된 등급은 I11의 CHECK가 삽입에서 거절한다.
@Import(
    TestcontainersConfiguration::class,
    TestClockConfiguration::class,
    InvariantCheck::class,
)
@SpringBootTest
class SeatLayoutTest {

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
    fun `12절 좌석 구성 - 1,000석 열차를 초기 데이터로 넣으면 좌석 행 수 1,000, 특등 250석, 일반 750석`() {
        val train = saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS, unitPrice = 30_000, firstClassUnitPrice = 50_000)

        val countsByGrade = jdbc.query(
            "select grade, count(*) from seat where train_id = ? group by grade",
            { rs, _ -> rs.getString(1) to rs.getInt(2) },
            train.id,
        ).toMap()

        // 명세 12절과 1절에서 계산한 값: A~E 5량 × 50석, F~T 15량 × 50석.
        assertEquals(1_000, countsByGrade.values.sum())
        assertEquals(250, countsByGrade["FIRST"])
        assertEquals(750, countsByGrade["STANDARD"])
    }
}
