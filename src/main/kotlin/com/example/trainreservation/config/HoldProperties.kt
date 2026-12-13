package com.example.trainreservation.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

// 명세 13절의 예시값이다. 실험하면서 바꿀 수 있게 설정으로 뺀다.
// 복구 기준(PaymentRecoveryProperties)과 같은 reservation 키 아래에 있다. 키 이름을 바꾸지 않으려고 접두사를 함께 쓴다.
@ConfigurationProperties("reservation")
data class HoldProperties(val holdDuration: Duration, val userSeatLimit: Int)
