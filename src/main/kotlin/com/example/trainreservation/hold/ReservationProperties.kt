package com.example.trainreservation.hold

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

// 명세 13절의 예시값이다. 실험하면서 바꿀 수 있게 설정으로 뺀다.
@ConfigurationProperties("reservation")
data class ReservationProperties(
	val holdDuration: Duration,
	val userSeatLimit: Int,
	val pendingRecoveryThreshold: Duration,
)
