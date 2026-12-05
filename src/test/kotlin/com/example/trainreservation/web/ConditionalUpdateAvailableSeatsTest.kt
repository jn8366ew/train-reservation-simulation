package com.example.trainreservation.web

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClockConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import

// 잔여 좌석 조회의 계약을 조건부 UPDATE 방식에 돌린다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest(properties = ["reservation.hold-creation=conditional-update"])
@AutoConfigureMockMvc
class ConditionalUpdateAvailableSeatsTest : AvailableSeatsTest()
