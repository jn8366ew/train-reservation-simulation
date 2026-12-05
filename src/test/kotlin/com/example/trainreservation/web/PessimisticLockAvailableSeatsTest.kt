package com.example.trainreservation.web

import com.example.trainreservation.TestcontainersConfiguration
import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.TestClockConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import

// 잔여 좌석 조회의 계약을 비관적 락 방식(기본값)에 돌린다. 설정을 주지 않는 것은 10-1a의 고정 테스트와 같다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class, InvariantCheck::class)
@SpringBootTest
@AutoConfigureMockMvc
class PessimisticLockAvailableSeatsTest : AvailableSeatsTest()
