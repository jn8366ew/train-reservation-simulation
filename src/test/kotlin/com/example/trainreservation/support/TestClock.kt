package com.example.trainreservation.support

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

// 작업 규칙 6절: 시계의 값은 테스트가 정한다. 실제 시간이 흐르기를 기다리지 않는다.
class TestClock(var now: Instant) : Clock() {
	override fun instant(): Instant = now
	override fun getZone(): ZoneId = ZoneOffset.UTC
	override fun withZone(zone: ZoneId): Clock = this
}

@TestConfiguration(proxyBeanMethods = false)
class TestClockConfiguration {

	// 운영용 시계 빈을 덮어쓰지 않고, 같은 타입 가운데 이 빈이 주입되게 한다.
	@Bean
	@Primary
	fun testClock(): TestClock = TestClock(Instant.parse("2026-12-01T10:00:00Z"))
}
