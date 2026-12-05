package com.example.trainreservation.hold

import org.springframework.data.redis.connection.RedisConnection
import org.springframework.data.redis.core.RedisCallback
import org.springframework.data.redis.core.StringRedisTemplate
import java.util.UUID

// 테스트 전용 재고 적재 도우미다. 운영 코드에는 재구성 기능을 두지 않는다(10-1b 조건).
// 재구성 절차(perf/redis-rebuild.sh)의 검증이나 성능 측정이 아니다. 테스트가 정한 값을 그대로 넣고 읽는다.
class RedisStockFixture(private val redis: StringRedisTemplate) {

	// 테스트 Redis의 키를 모두 지우고 재고를 넣은 뒤, 마지막에 신뢰 표시를 넣는다.
	fun reset(vararg stocks: Pair<Long, String>) {
		redis.execute(RedisCallback<Unit> { connection: RedisConnection -> connection.serverCommands().flushDb() })
		stocks.forEach { (trainId, value) -> redis.opsForValue().set(RedisSeatStore.stockKey(trainId), value) }
		redis.opsForValue().set(RedisSeatStore.VALID_KEY, "1")
	}

	// 다른 키를 지우지 않고 열차 하나의 재고 키만 넣는다. 테스트가 만든 열차에 처음 재고를 줄 때 쓴다.
	fun load(trainId: Long, total: Int) {
		redis.opsForValue().set(RedisSeatStore.stockKey(trainId), total.toString())
	}

	// 열차 하나의 재고 키만 지운다(재고 키 없음을 만든다).
	fun removeStock(trainId: Long) {
		redis.delete(RedisSeatStore.stockKey(trainId))
	}

	fun stock(trainId: Long): String? = redis.opsForValue().get(RedisSeatStore.stockKey(trainId))

	fun valid(): String? = redis.opsForValue().get(RedisSeatStore.VALID_KEY)

	fun removeValid() {
		redis.delete(RedisSeatStore.VALID_KEY)
	}

	fun record(executionId: UUID): Map<String, String> =
		redis.opsForHash<String, String>().entries(RedisSeatStore.execKey(executionId))

	fun writeRecord(executionId: UUID, fields: Map<String, String>) {
		redis.opsForHash<String, String>().putAll(RedisSeatStore.execKey(executionId), fields)
	}

	fun released(holdId: Long): String? = redis.opsForValue().get(RedisSeatStore.releasedKey(holdId))

	// 실행 기록 전부의 상태(RESERVED, UNDONE). 되돌림이 없었음을 Redis 쪽에서 직접 본다(10-1d). 테스트 Redis에서만 KEYS를 쓴다.
	fun executions(): Map<String, String?> =
		redis.keys(RedisSeatStore.EXEC_KEY_PREFIX + "*")
			.associate { it.removePrefix(RedisSeatStore.EXEC_KEY_PREFIX) to redis.opsForHash<String, String>().get(it, "state") }
}
