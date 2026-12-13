package com.example.trainreservation.payment.integration

import com.example.trainreservation.TrainReservationSpringApplication
import com.example.trainreservation.config.PaymentRecoveryProperties
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.repository.HoldRepository
import com.example.trainreservation.hold.scheduler.HoldExpirationScheduler
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.payment.domain.PaymentAttemptStatus
import com.example.trainreservation.payment.dto.command.StartPaymentCommand
import com.example.trainreservation.payment.dto.result.PaymentBegin
import com.example.trainreservation.payment.gateway.FakeOutcome
import com.example.trainreservation.payment.gateway.FakePaymentGateway
import com.example.trainreservation.payment.gateway.PgResponse
import com.example.trainreservation.payment.repository.PaymentAttemptRepository
import com.example.trainreservation.payment.scheduler.PaymentRecoveryJob
import com.example.trainreservation.payment.scheduler.PaymentRecoveryScheduler
import com.example.trainreservation.payment.service.PaymentCommandService
import com.example.trainreservation.reservation.repository.ReservationRepository
import com.example.trainreservation.support.clock.TestClock
import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.support.invariant.InvariantCheck
import com.example.trainreservation.train.repository.TrainRepository
import org.junit.jupiter.api.Test
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// 실험 4 문서 4절 "재시작 테스트". 컨테이너를 테스트가 직접 띄우고 컨텍스트 둘을 차례로 만들고 닫는다.
// 공용 설정은 컨테이너가 컨텍스트의 빈이라 컨텍스트를 닫으면 DB도 멈춘다. 공용 컨텍스트 캐시도 건드리지 않는다.
// 매번 새 컨테이너라 테이블을 비우지 않는다.
class RestartRecoveryTest {

    private val user = "user-restart"

    @Test
    fun `12절 장애 지점 PG가 승인한 뒤 결과 반영 전에 중단, 재시작, M6 - 새 컨텍스트의 복구 작업이 저장된 승인으로 확정한다`() {
        PostgreSQLContainer(DockerImageName.parse("postgres:18")).use { db ->
            db.start()

            val started = start(db).use { ctx ->
                assertNoSchedulers(ctx)
                ctx.getBean(TestClock::class.java).now = Instant.parse("2026-12-01T10:00:00Z")
                val train = saveTrainWithSeats(
                    ctx.getBean(TrainRepository::class.java),
                    ctx.getBean(JdbcTemplate::class.java),
                    ALL_SEAT_NUMBERS.take(10),
                    unitPrice = 30_000,
                    firstClassUnitPrice = 50_000,
                )
                val hold = assertIs<HoldCreation.Created>(
                    ctx.getBean(
                        HoldCommandService::class.java,
                    ).createHold(CreateHoldCommand(user, train.id!!, listOf("A1", "A2"), requestKey = "hold-1")),
                ).hold
                val payments = ctx.getBean(PaymentCommandService::class.java)
                val started =
                    assertIs<PaymentBegin.Started>(payments.begin(StartPaymentCommand(user, hold.id, "pay-1")))
                // 결과 반영 전에 멈춘 것으로 본다. 모의 PG에는 승인이 커밋돼 있다.
                assertEquals(PgResponse.Approved, payments.requestPg(started))
                started
            }

            // 빈과 메모리 상태(모의 PG 설정, 시계)가 모두 새로 만들어진다.
            start(db).use { ctx ->
                assertNoSchedulers(ctx)
                // 확정이 저장된 승인에서만 나올 수 있게 한다. 모의 PG의 기록이 사라졌다면 거절로 끝난다(M6).
                ctx.getBean(FakePaymentGateway::class.java).nextOutcome = FakeOutcome.DECLINE
                val attempts = ctx.getBean(PaymentAttemptRepository::class.java)
                val createdAt = attempts.findById(started.attemptId).orElseThrow().createdAt
                val threshold = ctx.getBean(PaymentRecoveryProperties::class.java).pendingRecoveryThreshold
                ctx.getBean(TestClock::class.java).now = createdAt.plus(threshold).plusSeconds(1)

                ctx.getBean(PaymentRecoveryJob::class.java).run()

                val fake = ctx.getBean(FakePaymentGateway::class.java)
                assertEquals(
                    HoldStatus.CONFIRMED,
                    ctx.getBean(HoldRepository::class.java).findById(started.holdId).orElseThrow().status,
                )
                assertEquals(PaymentAttemptStatus.SUCCEEDED, attempts.findById(started.attemptId).orElseThrow().status)
                assertNotNull(ctx.getBean(ReservationRepository::class.java).findByHoldId(started.holdId))
                assertEquals(1, fake.approvalCount(started.attemptId))
                ctx.getBean(InvariantCheck::class.java).assertAll()
            }
        }
    }

    // 웹 서버는 띄우지 않는다. builder의 기본값은 실제 서버(8080)를 띄운다.
    private fun start(db: PostgreSQLContainer): ConfigurableApplicationContext = SpringApplicationBuilder(
        TrainReservationSpringApplication::class.java,
        TestClockConfiguration::class.java,
        InvariantCheck::class.java,
    )
        .properties(
            "spring.main.web-application-type=none",
            "spring.datasource.url=${db.jdbcUrl}",
            "spring.datasource.username=${db.username}",
            "spring.datasource.password=${db.password}",
        )
        .run()

    // 테스트용 설정(config/application.yaml)으로 두 자동 실행이 꺼져 있어야 한다. 켜져 있으면 테스트가 부른 복구가 확정시켰는지 알 수 없다.
    private fun assertNoSchedulers(ctx: ConfigurableApplicationContext) {
        assertTrue(ctx.getBeansOfType(HoldExpirationScheduler::class.java).isEmpty(), "만료 작업의 자동 실행이 켜져 있다")
        assertTrue(ctx.getBeansOfType(PaymentRecoveryScheduler::class.java).isEmpty(), "복구 작업의 자동 실행이 켜져 있다")
    }
}
