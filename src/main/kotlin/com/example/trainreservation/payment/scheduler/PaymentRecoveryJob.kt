package com.example.trainreservation.payment.scheduler

import com.example.trainreservation.payment.service.PaymentRecoveryService
import org.springframework.stereotype.Component

// 자동 실행은 PaymentRecoveryScheduler가 한다. 테스트는 run()을 직접 부른다.
@Component
class PaymentRecoveryJob(private val service: PaymentRecoveryService) {

    // 재요청한 시도 수를 돌려준다.
    fun run(): Int = service.recoverPayments()
}
