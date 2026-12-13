package com.example.trainreservation.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

// 명세 7절: 시각은 교체할 수 있는 시계에서만 읽는다. 테스트는 이 빈을 바꿔 끼운다.
@Configuration(proxyBeanMethods = false)
class ClockConfiguration {

    @Bean
    fun clock(): Clock = Clock.systemUTC()
}
