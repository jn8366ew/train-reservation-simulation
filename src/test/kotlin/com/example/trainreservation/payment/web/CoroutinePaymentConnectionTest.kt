package com.example.trainreservation.payment.web

import com.example.trainreservation.config.HttpPaymentGatewayProperties
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.repository.HoldRepository
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.payment.repository.PaymentAttemptRepository
import com.example.trainreservation.support.clock.TestClock
import com.example.trainreservation.support.container.MockPgContainersConfiguration
import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.HttpPgTestControl
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.repository.TrainRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs

// ADR 0012 완료 기준: 결제 시작을 coroutine 방식과 HTTP 구현으로 실행해 승인이 반영되는지 본다(작업 규칙 6절 예외 4).
// 서비스를 직접 부르지 않고 HTTP 요청으로 보낸다. 요청이 비동기 처리로 넘어간 것(asyncStarted)을 확인한 뒤 결과를 받는다.
// 승인 횟수는 모의 PG의 제어용 API로 단언하고, 공용 검사는 I8을 빼고 실행한다(HttpPaymentConnectionTest와 같은 이유, ADR 0006 감수한 것).
@Import(MockPgContainersConfiguration::class)
@SpringBootTest(properties = ["payment.gateway=http", "payment.start-model=coroutine"])
@AutoConfigureMockMvc
class CoroutinePaymentConnectionTest {

    @Autowired
    lateinit var mvc: MockMvc

    @Autowired
    lateinit var holdService: HoldCommandService

    @Autowired
    lateinit var trains: TrainRepository

    @Autowired
    lateinit var holds: HoldRepository

    @Autowired
    lateinit var attempts: PaymentAttemptRepository

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Autowired
    lateinit var clock: TestClock

    @Autowired
    lateinit var invariants: InvariantCheck

    @Autowired
    lateinit var properties: HttpPaymentGatewayProperties

    @Autowired
    lateinit var jsonMapper: JsonMapper

    private val user = "user-" + UUID.randomUUID()

    @AfterEach
    fun checkInvariants() {
        invariants.assertAll(checkI8 = false)
    }

    @Test
    fun `ADR 0012 완료 기준 - coroutine 방식과 HTTP 구현으로 결제를 시작해 승인이 반영된다(예약 확정, 승인 1회)`() {
        val control = HttpPgTestControl(properties.baseUrl, jsonMapper)
        // 결과 지정과 장애 설정은 전역이다. 다른 테스트의 뒷정리에 기대지 않게 기본값으로 맞춘다.
        control.reset()
        val train =
            saveTrainWithSeats(
                trains,
                jdbc,
                ALL_SEAT_NUMBERS.take(10),
                unitPrice = 30_000,
                firstClassUnitPrice = 50_000,
            )
        clock.now = Instant.parse("2026-12-01T10:00:00Z")
        val hold = assertIs<HoldCreation.Created>(
            holdService.createHold(
                CreateHoldCommand(
                    user,
                    train.id!!,
                    listOf("A1", "A2"),
                    "key-" + UUID.randomUUID(),
                ),
            ),
        ).hold

        val started = mvc.perform(
            post("/holds/${hold.id}/payments")
                .header("X-User-Id", user)
                .header("Idempotency-Key", "pay-1"),
        ).andExpect(request().asyncStarted()).andReturn()
        // PG 호출을 기다린다. 상한은 실패 판정용이다.
        started.getAsyncResult(30_000)
        mvc.perform(asyncDispatch(started))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("SUCCEEDED"))

        assertEquals(HoldStatus.CONFIRMED, holds.findById(hold.id).orElseThrow().status)
        val attempt = attempts.findByHoldId(hold.id).single()
        assertEquals(1, control.approvalCount(attempt.id!!))
    }
}
