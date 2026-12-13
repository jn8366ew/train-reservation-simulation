package com.example.trainreservation.payment.scheduler

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled

// 명세 13절: 복구 작업 주기. 작업 규칙 6절: 테스트에서는 꺼 두고 run()을 직접 부른다.
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "reservation.recovery", name = ["enabled"], havingValue = "true")
class PaymentRecoveryScheduler(private val job: PaymentRecoveryJob) {

    // 앞 실행이 끝난 뒤부터 주기를 센다. 실행이 겹치지 않는다(명세 13절).
    @Scheduled(fixedDelayString = "\${reservation.recovery.interval}")
    fun recover() {
        job.run()
    }
}
