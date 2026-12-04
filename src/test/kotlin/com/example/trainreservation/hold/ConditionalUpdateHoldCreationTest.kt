package com.example.trainreservation.hold

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClockConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

// 선점 생성 테스트를 조건부 UPDATE 방식에 돌린다(ADR 0009).
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["reservation.hold-creation=conditional-update", "logging.level.org.hibernate.SQL=debug"])
class ConditionalUpdateHoldCreationTest : HoldCreationTest()
