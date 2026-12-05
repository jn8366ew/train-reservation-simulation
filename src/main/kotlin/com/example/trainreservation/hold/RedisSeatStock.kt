package com.example.trainreservation.hold

import com.example.trainreservation.train.TrainRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.dao.DataAccessException
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

// Redis 방식의 반환과 잔여 조회다(ADR 0010 "바꿔 끼울 자리", "반환과 되돌림의 위치").
@Component
@ConditionalOnProperty(name = ["reservation.hold-creation"], havingValue = "redis")
class RedisSeatStock(
	private val store: RedisSeatStore,
	private val trains: TrainRepository,
) : SeatStock {

	// 반환 전이의 트랜잭션에 afterCommit을 등록한다. Redis 반환은 그 전이의 커밋이 끝난 뒤에만 부른다(명세 8절).
	// 활성 트랜잭션이 없으면 등록이 예외로 실패한다. 반환 전이는 늘 트랜잭션 안에서 부르므로, 밖에서 부르는 잘못을 드러낸다.
	// 콜백에는 선점 식별자, 열차, 수량만 넘긴다. 콜백에서 DB 작업을 하지 않는다.
	override fun release(hold: Hold) {
		val holdId = hold.id!!
		val trainId = hold.trainId
		val seats = hold.seats
		TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
			override fun afterCommit() = releaseAfterCommit(holdId, trainId, seats)
		})
	}

	// 명세 8절: DB 전이의 성공과 Redis 반환의 성공을 분리하고, 반환의 실패를 호출자에게 던지지 않는다. 다시 부르지 않는다.
	// 응답은 이미 커밋된 전이의 응답이다. 그래서 이 함수는 예외를 내보내지 않는다.
	internal fun releaseAfterCommit(holdId: Long, trainId: Long, seats: Int) {
		val result = try {
			store.release(holdId, trainId, seats)
		} catch (e: RuntimeException) {
			log.error("커밋 뒤의 반환이 실패했다. 다시 부르지 않는다: hold={}, train={}, seats={}", holdId, trainId, seats, e)
			return
		}
		when (result) {
			// 이미 반환됨은 Lettuce가 다시 보낸 명령이 먼저 반영된 경우에도 온다. 정상이다.
			RedisStockResult.Released, RedisStockResult.AlreadyReleased -> Unit
			// 키를 만들지 않는다(근거 없는 재고를 만들지 않는다). 신뢰 표시는 지우지 않는다(그 요청만의 문제다).
			RedisStockResult.NoStockKey -> log.error("재고 키가 없어 반환하지 못했다: hold={}, train={}, seats={}", holdId, trainId, seats)
			RedisStockResult.Untrusted -> log.warn("반환하지 못했다(믿을 수 없음): hold={}, train={}, seats={}", holdId, trainId, seats)
		}
	}

	// 명세 8절: 열차 존재를 DB에서 먼저 본다. 없는 열차는 Redis에서도 재고 키 없음이라 순서를 바꾸면 404가 503이 된다.
	// DB 조회의 오류는 그대로 올린다. 재고 저장소를 쓸 수 없음으로 바꾸는 것은 Redis 쪽의 결과와 예외뿐이다.
	override fun available(trainId: Long): Int? {
		if (!trains.existsById(trainId)) return null
		val result = try {
			store.available(trainId)
		} catch (e: SeatStoreScriptError) {
			throw SeatStoreUnavailableException("잔여 조회 스크립트 오류: train=$trainId", e)
		} catch (e: DataAccessException) {
			throw SeatStoreUnavailableException("Redis에 닿지 않거나 시간을 넘겼다: train=$trainId", e)
		}
		return when (result) {
			is RedisStockResult.Available -> result.seats
			RedisStockResult.NoStockKey -> throw SeatStoreUnavailableException("재고 키가 없다: train=$trainId", null)
			RedisStockResult.Untrusted -> throw SeatStoreUnavailableException("신뢰 표시가 없다: train=$trainId", null)
		}
	}

	private companion object {
		private val log = LoggerFactory.getLogger(RedisSeatStock::class.java)
	}
}

// 잔여 조회에서 재고 저장소를 쓸 수 없거나 믿을 수 없다(명세 16절 503). 생성은 거절 값으로, 조회는 이 예외로 503을 표현한다.
class SeatStoreUnavailableException(message: String, cause: Throwable?) : RuntimeException(message, cause)
