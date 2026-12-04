package com.example.trainreservation.hold

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClockConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

// 선점 생성 테스트를 비관적 락 방식에 돌린다. 설정을 주지 않아 기본값으로 고르는 것도 함께 지난다(ADR 0009).
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["logging.level.org.hibernate.SQL=debug"])
class PessimisticLockHoldCreationTest : HoldCreationTest()
