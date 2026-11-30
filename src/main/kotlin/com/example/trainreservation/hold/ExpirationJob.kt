package com.example.trainreservation.hold

import org.springframework.stereotype.Component
import java.time.Clock

// 자동 실행은 ExpirationScheduler가 한다. 테스트는 run()을 직접 부른다.
@Component
class ExpirationJob(
	private val holds: HoldRepository,
	private val service: HoldService,
	private val clock: Clock,
) {

	// 만료 처리한 선점 수를 돌려준다.
	fun run(): Int {
		val candidates = holds.findIdsExpiredAt(HoldStatus.ACTIVE, clock.instant())
		// 선점마다 별도 트랜잭션이다. 한 건이 경합에서 져도 나머지는 반영된다.
		return candidates.count { service.expire(it) }
	}
}
