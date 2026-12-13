package com.example.trainreservation.payment.integration

import com.example.trainreservation.config.HttpPaymentGatewayProperties
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.repository.HoldRepository
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.dto.result.PaymentOutcome
import com.example.trainreservation.payment.repository.PaymentAttemptRepository
import com.example.trainreservation.payment.service.PaymentCommandService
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
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs

// ADR 0006 완료 기준: HTTP 구현으로 결제를 시작해 승인이 반영되는지 본다(작업 규칙 6절 예외 2).
// 승인 횟수는 모의 PG의 제어용 API로 직접 단언하고, 공용 검사는 I8을 빼고 실행한다(ADR 0006 감수한 것).
// 시도 상태, 금액, 남은 좌석 수는 가짜 구현의 PaymentTest가 본다(한 규칙은 한 계층에서 한 번).
@Import(MockPgContainersConfiguration::class)
@SpringBootTest(properties = ["payment.gateway=http"])
class HttpPaymentConnectionTest {

    @Autowired
    lateinit var payments: PaymentCommandService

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

    // payment.gateway=http일 때만 만들어진다. 주입되면 HTTP 구현이 골라진 것이다.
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
    fun `ADR 0006 완료 기준 - HTTP 구현으로 결제를 시작해 승인이 반영된다(예약 확정, 승인 1회)`() {
        val control = HttpPgTestControl(properties.baseUrl, jsonMapper)
        // 결과 지정과 장애 설정은 전역이고 HTTP 계약 테스트와 같은 모의 PG를 쓴다. 다른 테스트의 뒷정리에 기대지 않게 기본값으로 맞춘다.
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

        val result = payments.startPayment(StartPaymentCommand(user, hold.id, "pay-1"))

        assertEquals(PaymentOutcome.Confirmed, result)
        assertEquals(HoldStatus.CONFIRMED, holds.findById(hold.id).orElseThrow().status)
        val attempt = attempts.findByHoldId(hold.id).single()
        assertEquals(1, control.approvalCount(attempt.id!!))
    }
}
