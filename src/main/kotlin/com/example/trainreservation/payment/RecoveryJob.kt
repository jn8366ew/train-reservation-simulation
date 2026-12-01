package com.example.trainreservation.payment

import com.example.trainreservation.hold.PaymentAttemptStatus
import com.example.trainreservation.hold.ReservationProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock

// 명세 10절 복구 규칙. 자동 실행은 RecoveryScheduler가 한다. 테스트는 run()을 직접 부른다.
// 트랜잭션을 걸지 않는다. 명세 9절: PG 호출은 DB 트랜잭션 밖에서 하고, 결과 반영은 시도마다 따로 커밋한다.
@Component
class RecoveryJob(
	private val attempts: PaymentAttemptRepository,
	private val gateway: PaymentGateway,
	private val transactions: PaymentTransactions,
	private val properties: ReservationProperties,
	private val clock: Clock,
) {

	// 재요청한 시도 수를 돌려준다. 반영으로 상태가 바뀐 수가 아니다(실험 4 문서 4절).
	// 한 시도에서 예외가 나면 이번 실행의 나머지는 처리하지 않는다. 다음 실행이 다시 집는다(실험 4 문서 6절 한계).
	fun run(): Int {
		val pendingBefore = clock.instant().minus(properties.pendingRecoveryThreshold)
		val targets = attempts.findRecoveryTargets(pendingBefore, PaymentAttemptStatus.PENDING, PaymentAttemptStatus.UNKNOWN)
		targets.forEach { attempt ->
			// 명세 9절: 저장된 키와 금액을 그대로 보낸다. 다시 계산하지 않는다.
			val response = gateway.pay(attempt.id!!, attempt.pgIdempotencyKey, attempt.amount)
			// 명세 8절: 반영은 결제 시작의 결과 반영과 같은 경로다. 조회 뒤 이미 확정됐으면 현재 상태를 보고 바꾸지 않는다.
			transactions.applyResult(attempt.holdId, attempt.id!!, resultOf(response, attempt.id!!))
		}
		return targets.size
	}
}

// 명세 13절: 복구 작업 주기. 작업 규칙 6절: 테스트에서는 꺼 두고 run()을 직접 부른다.
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "reservation.recovery", name = ["enabled"], havingValue = "true")
class RecoveryScheduler(private val job: RecoveryJob) {

	// 앞 실행이 끝난 뒤부터 주기를 센다. 실행이 겹치지 않는다(명세 13절).
	@Scheduled(fixedDelayString = "\${reservation.recovery.interval}")
	fun recover() {
		job.run()
	}
}
