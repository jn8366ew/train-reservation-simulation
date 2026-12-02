package com.example.trainreservation.payment

import com.example.trainreservation.TrainReservationSpringApplication
import com.example.trainreservation.hold.ExpirationScheduler
import com.example.trainreservation.hold.HoldCreation
import com.example.trainreservation.hold.HoldRepository
import com.example.trainreservation.hold.HoldService
import com.example.trainreservation.hold.HoldStatus
import com.example.trainreservation.hold.PaymentAttemptStatus
import com.example.trainreservation.hold.ReservationProperties
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClock
import com.example.trainreservation.support.TestClockConfiguration
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import org.junit.jupiter.api.Test
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.context.TypeExcludeFilter
import org.springframework.boot.test.context.TestComponent
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.type.classreading.MetadataReader
import org.springframework.core.type.classreading.MetadataReaderFactory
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
				val train = ctx.getBean(TrainRepository::class.java)
					.save(Train(totalSeats = 10, availableSeats = 10, unitPrice = 50_000))
				val hold = assertIs<HoldCreation.Created>(
					ctx.getBean(HoldService::class.java).create(user, train.id!!, seats = 2, requestKey = "hold-1"),
				).hold
				val payments = ctx.getBean(PaymentService::class.java)
				val started = assertIs<PaymentBegin.Started>(payments.begin(user, hold.id!!, "pay-1"))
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
				val threshold = ctx.getBean(ReservationProperties::class.java).pendingRecoveryThreshold
				ctx.getBean(TestClock::class.java).now = createdAt.plus(threshold).plusSeconds(1)

				ctx.getBean(RecoveryJob::class.java).run()

				val fake = ctx.getBean(FakePaymentGateway::class.java)
				assertEquals(HoldStatus.CONFIRMED, ctx.getBean(HoldRepository::class.java).findById(started.holdId).orElseThrow().status)
				assertEquals(PaymentAttemptStatus.SUCCEEDED, attempts.findById(started.attemptId).orElseThrow().status)
				assertNotNull(ctx.getBean(ReservationRepository::class.java).findByHoldId(started.holdId))
				assertEquals(1, fake.approvalCount(started.attemptId))
				ctx.getBean(InvariantCheck::class.java).assertAll()
			}
		}
	}

	// 웹 서버는 띄우지 않는다. builder의 기본값은 실제 서버(8080)를 띄운다.
	private fun start(db: PostgreSQLContainer): ConfigurableApplicationContext =
		SpringApplicationBuilder(TrainReservationSpringApplication::class.java, TestClockConfiguration::class.java, InvariantCheck::class.java)
			.initializers({ ctx -> ctx.beanFactory.registerSingleton("testClassExcludeFilter", TestClassExcludeFilter()) })
			.properties(
				"spring.main.web-application-type=none",
				"spring.datasource.url=${db.jdbcUrl}",
				"spring.datasource.username=${db.username}",
				"spring.datasource.password=${db.password}",
			)
			.run()

	// 테스트용 설정(config/application.yaml)으로 두 자동 실행이 꺼져 있어야 한다. 켜져 있으면 테스트가 부른 복구가 확정시켰는지 알 수 없다.
	private fun assertNoSchedulers(ctx: ConfigurableApplicationContext) {
		assertTrue(ctx.getBeansOfType(ExpirationScheduler::class.java).isEmpty(), "만료 작업의 자동 실행이 켜져 있다")
		assertTrue(ctx.getBeansOfType(RecoveryScheduler::class.java).isEmpty(), "복구 작업의 자동 실행이 켜져 있다")
	}

	// @SpringBootTest가 아닌 컨텍스트는 컴포넌트 스캔에서 테스트용 설정을 거르지 않는다. 거르지 않으면 공용
	// TestcontainersConfiguration이 스캔되어 컨테이너가 하나 더 뜨고 위의 DB 연결을 덮어쓴다.
	// 스프링이 테스트에서 쓰는 필터(TestTypeExcludeFilter)는 패키지 밖에서 쓸 수 없어 같은 일을 여기서 한다.
	private class TestClassExcludeFilter : TypeExcludeFilter() {
		override fun match(metadataReader: MetadataReader, metadataReaderFactory: MetadataReaderFactory): Boolean {
			val metadata = metadataReader.annotationMetadata
			return metadata.hasAnnotation(TestConfiguration::class.java.name) || metadata.hasAnnotation(TestComponent::class.java.name)
		}

		override fun equals(other: Any?): Boolean = other is TestClassExcludeFilter

		override fun hashCode(): Int = TestClassExcludeFilter::class.hashCode()
	}
}
