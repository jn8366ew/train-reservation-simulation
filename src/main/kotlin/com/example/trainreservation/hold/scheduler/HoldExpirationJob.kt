package com.example.trainreservation.hold.scheduler

import com.example.trainreservation.hold.service.HoldCommandService
import org.springframework.stereotype.Component

// 자동 실행은 HoldExpirationScheduler가 한다. 테스트는 run()을 직접 부른다.
@Component
class HoldExpirationJob(private val service: HoldCommandService) {

    // 만료 처리한 선점 수를 돌려준다.
    fun run(): Int = service.expireHolds()
}
