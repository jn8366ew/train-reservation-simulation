package com.example.trainreservation.hold.scheduler

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled

// 명세 13절: 만료 작업 주기. 작업 규칙 6절: 테스트에서는 꺼 두고 run()을 직접 부른다.
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "reservation.expiration", name = ["enabled"], havingValue = "true")
class HoldExpirationScheduler(private val job: HoldExpirationJob) {

    // 앞 실행이 끝난 뒤부터 주기를 센다. 실행이 겹치지 않는다.
    @Scheduled(fixedDelayString = "\${reservation.expiration.interval}")
    fun expire() {
        job.run()
    }
}
