package com.example.trainreservation.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

// 명세 13절의 PENDING 복구 기준. 선점 설정(HoldProperties)과 같은 reservation 키 아래에 있다.
// 키 이름을 바꾸지 않으려고 접두사를 함께 쓴다.
@ConfigurationProperties("reservation")
data class PaymentRecoveryProperties(val pendingRecoveryThreshold: Duration)
