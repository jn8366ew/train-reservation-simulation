package com.example.trainreservation.hold

import io.lettuce.core.RedisCommandExecutionException
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.stereotype.Component
import java.util.UUID

// ADR 0010 "Redis의 키와 스크립트": 확보, 되돌림, 반환, 잔여 조회를 스크립트 하나씩으로 부른다.
// 정해진 결과는 결과 타입으로, 그 밖의 응답은 예외로 돌려준다. 시간 초과와 연결 실패는 Spring의 예외를 그대로 올린다.
@Component
@ConditionalOnProperty(name = ["reservation.hold-creation"], havingValue = "redis")
class RedisSeatStore(private val redis: StringRedisTemplate) {

	fun reserve(executionId: UUID, trainId: Long, seats: Int): RedisStockResult.Reserve =
		when (val code = run(reserveCall(executionId, trainId, seats))[0]) {
			"RESERVED" -> RedisStockResult.Reserved
			"ALREADY_UNDONE" -> RedisStockResult.AlreadyUndone
			"NOT_ENOUGH" -> RedisStockResult.NotEnough
			"ARGUMENT_MISMATCH" -> RedisStockResult.ArgumentMismatch
			"NO_STOCK_KEY" -> RedisStockResult.NoStockKey
			"UNTRUSTED" -> RedisStockResult.Untrusted
			else -> unexpected(code)
		}

	fun undo(executionId: UUID): RedisStockResult.Undo =
		when (val code = run(undoCall(executionId))[0]) {
			"UNDONE" -> RedisStockResult.Undone
			"ALREADY_UNDONE" -> RedisStockResult.AlreadyUndone
			"NO_RECORD" -> RedisStockResult.NoRecord
			"NO_STOCK_KEY" -> RedisStockResult.NoStockKey
			"UNTRUSTED" -> RedisStockResult.Untrusted
			else -> unexpected(code)
		}

	fun release(holdId: Long, trainId: Long, seats: Int): RedisStockResult.Release =
		when (val code = run(releaseCall(holdId, trainId, seats))[0]) {
			"RELEASED" -> RedisStockResult.Released
			"ALREADY_RELEASED" -> RedisStockResult.AlreadyReleased
			"NO_STOCK_KEY" -> RedisStockResult.NoStockKey
			"UNTRUSTED" -> RedisStockResult.Untrusted
			else -> unexpected(code)
		}

	fun available(trainId: Long): RedisStockResult.Availability {
		val reply = run(availableCall(trainId))
		return when (val code = reply[0]) {
			"AVAILABLE" -> RedisStockResult.Available(reply.getOrNull(1)?.toIntOrNull() ?: unexpected(reply.toString()))
			"NO_STOCK_KEY" -> RedisStockResult.NoStockKey
			"UNTRUSTED" -> RedisStockResult.Untrusted
			else -> unexpected(code)
		}
	}

	// ADR 0010 "되돌림의 결과": 신뢰 표시 삭제만 한다. 재고나 실행 기록을 복원하거나 초기화하지 않는다(재구성 기능이 아니다).
	// 삭제의 실패가 호출자의 원래 결과나 예외를 덮어쓰지 않게 예외를 내보내지 않고, 삭제했는지만 돌려준다.
	fun invalidate(): Boolean =
		try {
			redis.delete(VALID_KEY)
			log.error("신뢰 표시를 지웠다(재구성 전까지 거절한다)")
			true
		} catch (e: RuntimeException) {
			log.error("신뢰 표시를 지우지 못했다", e)
			false
		}

	// 스크립트와 키·인자의 배치를 한곳에서 정한다. 테스트가 같은 스크립트를 직접 실행할 때도 이것을 쓴다(원문을 복사하지 않는다).
	internal fun reserveCall(executionId: UUID, trainId: Long, seats: Int) =
		ScriptCall(RESERVE, listOf(VALID_KEY, stockKey(trainId), execKey(executionId)), listOf(trainId.toString(), seats.toString()))

	internal fun undoCall(executionId: UUID) =
		ScriptCall(UNDO, listOf(VALID_KEY, execKey(executionId)), listOf(STOCK_KEY_PREFIX))

	internal fun releaseCall(holdId: Long, trainId: Long, seats: Int) =
		ScriptCall(RELEASE, listOf(VALID_KEY, stockKey(trainId), releasedKey(holdId)), listOf(seats.toString()))

	internal fun availableCall(trainId: Long) =
		ScriptCall(AVAILABLE, listOf(VALID_KEY, stockKey(trainId)), emptyList())

	// EVALSHA로 부르고, 서버의 스크립트 캐시에 없으면(NOSCRIPT) EVAL로 다시 부른다(Spring의 기본 실행기가 한다).
	private fun run(call: ScriptCall): List<String> {
		val reply = try {
			redis.execute(call.script, call.keys, *call.args.toTypedArray())
		} catch (e: DataAccessException) {
			if (!isCommandError(e)) throw e
			throw scriptError("스크립트가 오류를 돌려줬다: ${e.mostSpecificCause.message}", e)
		}
		val codes = reply?.map { it as? String }
		if (codes.isNullOrEmpty() || codes.any { it == null }) throw scriptError("알 수 없는 응답: $reply")
		return codes.filterNotNull()
	}

	private fun unexpected(reply: String): Nothing = throw scriptError("알 수 없는 응답: $reply")

	// ADR 0010 "불완전 실행" 3: 보조 조치로 신뢰 표시를 지운다. 차단의 근거는 스크립트 안의 삭제이고, 이 삭제가 실패해도 예외는 그대로 올린다.
	private fun scriptError(message: String, cause: Throwable? = null): SeatStoreScriptError {
		val error = SeatStoreScriptError(message, cause)
		try {
			redis.delete(VALID_KEY)
			log.error("Redis 재고 스크립트 오류. 신뢰 표시를 지웠다(재구성 전까지 거절한다): {}", message)
		} catch (e: RuntimeException) {
			error.addSuppressed(e)
			log.error("Redis 재고 스크립트 오류. 보조 삭제로 신뢰 표시를 지우지 못했다: {}", message, e)
		}
		return error
	}

	// 서버가 명령에 오류로 답한 경우만 스크립트 오류로 본다. 시간 초과와 연결 실패는 결과 불명이나 이용 불가로 그대로 올린다.
	private fun isCommandError(e: Throwable): Boolean =
		generateSequence(e as Throwable?) { it.cause }.any { it is RedisCommandExecutionException }

	internal class ScriptCall(val script: RedisScript<List<*>>, val keys: List<String>, val args: List<String>)

	companion object {
		private val log = LoggerFactory.getLogger(RedisSeatStore::class.java)

		const val VALID_KEY = "seat:valid"
		const val STOCK_KEY_PREFIX = "seat:stock:"
		const val EXEC_KEY_PREFIX = "seat:exec:"
		const val RELEASED_KEY_PREFIX = "seat:released:"

		fun stockKey(trainId: Long) = STOCK_KEY_PREFIX + trainId
		fun execKey(executionId: UUID) = EXEC_KEY_PREFIX + executionId
		fun releasedKey(holdId: Long) = RELEASED_KEY_PREFIX + holdId

		// 네 스크립트가 함께 쓰는 판단. KEYS[1]은 늘 신뢰 표시다.
		// - fail: 정해진 결과가 아닌 경우다. 신뢰 표시를 지우고 오류를 돌려준다(ADR 0010 "불완전 실행" 2).
		// - failed: redis.pcall이 돌려준 값이 서버의 오류 응답인지.
		// - count: 정상 정수(음이 아닌 정수, 앞자리 0 없음, 9자리 이하)면 수로, 아니면 nil로. 9자리로 묶어 Lua의 수 변환이 정확하게 한다.
		// - record: 확보 기록이 완전한 모양(train, seats, state 세 필드)이면 그 값을, 아니면 nil을 돌려준다.
		private const val COMMON = """
local function fail(err)
  redis.pcall('DEL', KEYS[1])
  return redis.error_reply(err)
end

local function failed(reply)
  return type(reply) == 'table' and reply.err ~= nil
end

local function count(s)
  if type(s) ~= 'string' or #s > 9 or not string.match(s, '^%d+$') then return nil end
  local v = tonumber(s)
  if tostring(v) ~= s then return nil end
  return v
end

local function record(flat)
  if #flat ~= 6 then return nil end
  local f = {}
  for i = 1, #flat, 2 do f[flat[i]] = flat[i + 1] end
  local train, seats, state = f['train'], f['seats'], f['state']
  if type(train) ~= 'string' or not string.match(train, '^%d+$') then return nil end
  local n = count(seats)
  if n == nil or n == 0 then return nil end
  if state ~= 'RESERVED' and state ~= 'UNDONE' then return nil end
  return train, seats, state
end

local valid = redis.pcall('GET', KEYS[1])
if failed(valid) then return fail(valid.err) end
if valid ~= '1' then return {'UNTRUSTED'} end
"""

		// 확보. KEYS = 신뢰 표시, 재고 키, 실행 기록 키. ARGV = 열차, 수량.
		// 변경 구간은 차감 → 완전한 RESERVED 기록이다(쓰기 순서). 앞 명령이 실패하면 다음 변경을 하지 않는다.
		// 9자리를 넘는 정상 모양의 수량(big)은 클라이언트가 보낼 수 있는 값이라 오류(신뢰 표시 삭제)로 보내지 않는다.
		// 수로 바꾸지 않고 모양으로만 판단한다. R은 9자리 이하라 채울 수 없으므로, 다른 판단을 지금 순서대로 한 뒤 마지막 재고 판단에서 부족이다.
		private const val RESERVE_SOURCE = "#!lua\n" + COMMON + """
local big = #ARGV[2] > 9 and string.match(ARGV[2], '^[1-9]%d*$') ~= nil
local n = nil
if not big then
  n = count(ARGV[2])
  if n == nil or n == 0 then return fail('SEATSTORE invalid arguments') end
end
if not string.match(ARGV[1], '^%d+$') then return fail('SEATSTORE invalid arguments') end
local stock = redis.pcall('GET', KEYS[2])
if failed(stock) then return fail(stock.err) end
if stock == false then return {'NO_STOCK_KEY'} end
local r = count(stock)
if r == nil then return fail('SEATSTORE invalid stock value') end
local flat = redis.pcall('HGETALL', KEYS[3])
if failed(flat) then return fail(flat.err) end
if #flat > 0 then
  local train, seats, state = record(flat)
  if train == nil then return fail('SEATSTORE invalid exec record') end
  if train ~= ARGV[1] or seats ~= ARGV[2] then return {'ARGUMENT_MISMATCH'} end
  if state == 'RESERVED' then return {'RESERVED'} end
  return {'ALREADY_UNDONE'}
end
if big or r < n then return {'NOT_ENOUGH'} end
local d = redis.pcall('DECRBY', KEYS[2], ARGV[2])
if failed(d) then return fail(d.err) end
local h = redis.pcall('HSET', KEYS[3], 'train', ARGV[1], 'seats', ARGV[2], 'state', 'RESERVED')
if failed(h) then return fail(h.err) end
return {'RESERVED'}
"""

		// 되돌림. KEYS = 신뢰 표시, 실행 기록 키. ARGV = 재고 키의 접두어(기록의 열차로 재고 키를 만든다).
		// 변경 구간은 UNDONE 표시 → 가산이다(쓰기 순서).
		private const val UNDO_SOURCE = "#!lua\n" + COMMON + """
local flat = redis.pcall('HGETALL', KEYS[2])
if failed(flat) then return fail(flat.err) end
if #flat == 0 then return {'NO_RECORD'} end
local train, seats, state = record(flat)
if train == nil then return fail('SEATSTORE invalid exec record') end
if state == 'UNDONE' then return {'ALREADY_UNDONE'} end
local stockKey = ARGV[1] .. train
local stock = redis.pcall('GET', stockKey)
if failed(stock) then return fail(stock.err) end
if stock == false then return {'NO_STOCK_KEY'} end
if count(stock) == nil then return fail('SEATSTORE invalid stock value') end
local h = redis.pcall('HSET', KEYS[2], 'state', 'UNDONE')
if failed(h) then return fail(h.err) end
local a = redis.pcall('INCRBY', stockKey, seats)
if failed(a) then return fail(a.err) end
return {'UNDONE'}
"""

		// 반환. KEYS = 신뢰 표시, 재고 키, 반환 표시 키. ARGV = 수량.
		// 변경 구간은 반환 표시(새로 넣었을 때만) → 가산이다(쓰기 순서).
		private const val RELEASE_SOURCE = "#!lua\n" + COMMON + """
local n = count(ARGV[1])
if n == nil or n == 0 then return fail('SEATSTORE invalid arguments') end
local stock = redis.pcall('GET', KEYS[2])
if failed(stock) then return fail(stock.err) end
if stock == false then return {'NO_STOCK_KEY'} end
if count(stock) == nil then return fail('SEATSTORE invalid stock value') end
local m = redis.pcall('SET', KEYS[3], '1', 'NX')
if failed(m) then return fail(m.err) end
if m == false then return {'ALREADY_RELEASED'} end
local a = redis.pcall('INCRBY', KEYS[2], ARGV[1])
if failed(a) then return fail(a.err) end
return {'RELEASED'}
"""

		// 잔여 조회. KEYS = 신뢰 표시, 재고 키. 값이 정상 정수가 아니면 예상하지 못한 상태로 보고 신뢰 표시를 지운다.
		private const val AVAILABLE_SOURCE = "#!lua\n" + COMMON + """
local stock = redis.pcall('GET', KEYS[2])
if failed(stock) then return fail(stock.err) end
if stock == false then return {'NO_STOCK_KEY'} end
if count(stock) == nil then return fail('SEATSTORE invalid stock value') end
return {'AVAILABLE', stock}
"""

		internal val RESERVE: RedisScript<List<*>> = DefaultRedisScript(RESERVE_SOURCE, List::class.java)
		internal val UNDO: RedisScript<List<*>> = DefaultRedisScript(UNDO_SOURCE, List::class.java)
		internal val RELEASE: RedisScript<List<*>> = DefaultRedisScript(RELEASE_SOURCE, List::class.java)
		internal val AVAILABLE: RedisScript<List<*>> = DefaultRedisScript(AVAILABLE_SOURCE, List::class.java)
	}
}
