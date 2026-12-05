package com.example.trainreservation.hold

import io.lettuce.core.ClientOptions
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

// Redis 방식(ADR 0010)에서만 쓰는 Lettuce 설정이다. 다른 두 방식의 애플리케이션에는 적용하지 않는다.
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["reservation.hold-creation"], havingValue = "redis")
class RedisSeatStoreConfiguration {

	// ADR 0010: 연결이 끊긴 동안 명령을 쌓아 두지 않고 바로 거절한다. 늦게 실행될 확보를 만들지 않으려는 것이다.
	// Boot가 만든 ClientOptions 빌더에 이 값만 바꾼다. 다른 옵션은 Boot와 Lettuce의 값을 그대로 둔다.
	@Bean
	fun rejectCommandsWhileDisconnected(): LettuceClientOptionsBuilderCustomizer =
		LettuceClientOptionsBuilderCustomizer { builder ->
			builder.disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
		}
}
