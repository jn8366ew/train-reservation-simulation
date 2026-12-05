package com.example.trainreservation

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName

// Redis 방식의 테스트에만 붙인다. 기존 두 방식의 테스트는 이 설정을 가져오지 않는다.
@TestConfiguration(proxyBeanMethods = false)
class RedisTestcontainersConfiguration {

	// ADR 0010 "Redis 설정과 측정용 Redis": 지속성을 끄고, 메모리가 차면 쓰기를 거절한다.
	// 이미지가 /data를 볼륨으로 선언하므로 tmpfs를 붙여 이름 없는 볼륨이 생기지 않게 한다.
	// apply를 쓰는 이유: GenericContainer의 with 메서드는 자기 타입 매개변수를 돌려주어 Kotlin에서 이어 부를 수 없다.
	@Bean
	@ServiceConnection(name = "redis")
	fun redisContainer(): GenericContainer<*> =
		GenericContainer<Nothing>(DockerImageName.parse("redis:8.0")).apply {
			withExposedPorts(6379)
			withCommand("redis-server", "--save", "", "--appendonly", "no", "--maxmemory-policy", "noeviction")
			withTmpFs(mapOf("/data" to "rw"))
		}
}
