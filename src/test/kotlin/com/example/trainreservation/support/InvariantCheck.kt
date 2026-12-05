package com.example.trainreservation.support

import com.example.trainreservation.hold.RedisSeatStore
import com.example.trainreservation.hold.ReservationProperties
import com.example.trainreservation.payment.FakePaymentGateway
import com.example.trainreservation.payment.PaymentGateway
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.TestComponent
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import kotlin.test.fail

// 작업 규칙 6절: 불변 조건은 공용 검사 하나로 만들어 통합 테스트와 동시성 테스트 끝에 실행한다.
// DB에 남은 값만으로 확인할 수 있는 것만 담는다. I3, I5, I7은 변경 이력이 필요해 여기서 다루지 않는다.
// I7은 반환이 중복되면 I1이 깨지므로 I1이 대신 잡는다.
// I8은 모의 PG 테이블을 직접 읽는다. 애플리케이션 코드가 아니라 테스트 확인 수단이라 허용된다(명세 11절).
// Redis 방식에서는 I1 대신 명세 6절의 Redis 방식 식을 검사한다(작업 규칙 6절). R은 테스트 Redis의 재고 키를 직접 읽는다.
// 검사 대상 열차는 DB의 열차 전부다. Redis 방식의 테스트는 DB와 Redis를 같은 범위(테스트마다)로 초기화하므로, DB에 있는 열차는 모두 재고 키가 있어야 한다.
// 재고 키가 없다는 이유로 열차를 자동으로 빼지 않는다. 의도적으로 키를 없앤 열차만 keylessTrains로 받아 R 검사를 뺀다.
@TestComponent
class InvariantCheck(
	private val jdbc: JdbcTemplate,
	private val properties: ReservationProperties,
	private val gateway: PaymentGateway,
	private val redis: ObjectProvider<StringRedisTemplate>,
	@Value("\${reservation.hold-creation:pessimistic-lock}") private val holdCreation: String,
) {

	// I8은 가짜 구현의 mock_pg.payment를 읽는다. HTTP 구현에서는 이 테이블이 늘 비어 있어 확인 없이 통과하므로 checkI8 = false로 부른다(ADR 0006 감수한 것).
	// 기본값은 확인이다. 기존 테스트가 실수로 I8을 건너뛰지 않게 하기 위해서다.
	// keylessTrains: 테스트가 의도적으로 재고 키를 두지 않은 열차(Redis 방식, 명세 12절 "재고 키 없음"). 그 열차도 0 ≤ S ≤ T는 검사한다.
	fun assertAll(checkI8: Boolean = true, keylessTrains: Set<Long> = emptySet()) {
		// 반대로 HTTP 테스트가 인자를 빼먹으면 빈 테이블을 읽고 통과하므로 막는다.
		check(!checkI8 || gateway is FakePaymentGateway) { "HTTP 구현에서는 I8을 확인할 수 없다. checkI8 = false로 부른다." }
		check(keylessTrains.isEmpty() || holdCreation == REDIS) { "재고 키를 뺄 열차는 Redis 방식에서만 받는다." }
		val violations = buildList {
			if (holdCreation == REDIS) addAll(redisStock(keylessTrains)) else addAll(query("I1", I1))
			addAll(query("I2", I2, properties.userSeatLimit))
			addAll(query("I4", I4))
			addAll(query("I6", I6))
			if (checkI8) addAll(query("I8", I8))
			addAll(query("I9", I9))
		}
		if (violations.isNotEmpty()) fail("불변 조건 위반:\n" + violations.joinToString("\n"))
	}

	private fun query(name: String, sql: String, vararg args: Any): List<String> =
		jdbc.queryForList(sql, String::class.java, *args).map { "$name: $it" }

	// 명세 6절 Redis 방식: 0 ≤ S ≤ T, 0 ≤ R ≤ T − S. S는 ACTIVE, PAYING, CONFIRMED 선점의 좌석 합이다.
	private fun redisStock(keylessTrains: Set<Long>): List<String> {
		val stocks = redis.getObject().opsForValue()
		return jdbc.query(TRAIN_SEATS) { row, _ -> Triple(row.getLong("id"), row.getLong("total"), row.getLong("owned")) }
			.flatMap { (trainId, total, owned) ->
				buildList {
					if (owned < 0 || owned > total) add("I1(Redis): train $trainId, S=$owned, T=$total")
					if (trainId !in keylessTrains) {
						val raw = stocks.get(RedisSeatStore.stockKey(trainId))
						val r = raw?.toLongOrNull()
						if (r == null) add("I1(Redis): train $trainId, 재고 키가 없거나 정수가 아니다($raw)")
						else if (r < 0 || r > total - owned) add("I1(Redis): train $trainId, R=$r, T=$total, S=$owned")
					}
				}
			}
	}

	private companion object {
		const val REDIS = "redis"

		const val TRAIN_SEATS = """
			select t.id, t.total_seats as total,
			       coalesce((select sum(h.seats) from hold h
			                 where h.train_id = t.id and h.status in ('ACTIVE', 'PAYING', 'CONFIRMED')), 0) as owned
			from train t
		"""

		const val I1 = """
			select 'train ' || t.id from train t
			left join (
			    select train_id,
			           sum(case when status in ('ACTIVE', 'PAYING') then seats else 0 end) as held,
			           sum(case when status = 'CONFIRMED' then seats else 0 end) as confirmed
			    from hold group by train_id
			) h on h.train_id = t.id
			where t.available_seats < 0
			   or t.available_seats + coalesce(h.held, 0) + coalesce(h.confirmed, 0) <> t.total_seats
		"""

		const val I2 = """
			select 'user ' || user_id || ', train ' || train_id from hold
			where status in ('ACTIVE', 'PAYING', 'CONFIRMED')
			group by user_id, train_id
			having sum(seats) > ?
		"""

		const val I4 = """
			select 'hold ' || h.id from hold h
			where (select count(*) from payment_attempt a
			       where a.hold_id = h.id and a.status in ('PENDING', 'UNKNOWN')) > 1
			   or (h.status = 'PAYING' and not exists (
			           select 1 from payment_attempt a
			           where a.id = h.current_attempt_id and a.hold_id = h.id and a.status in ('PENDING', 'UNKNOWN')))
			   or (h.status in ('ACTIVE', 'CONFIRMED', 'EXPIRED', 'CANCELLED') and exists (
			           select 1 from payment_attempt a
			           where a.hold_id = h.id and a.status in ('PENDING', 'UNKNOWN')))
		"""

		const val I6 = """
			select 'hold ' || h.id from hold h
			where (select count(*) from payment_attempt a where a.hold_id = h.id and a.status = 'SUCCEEDED') > 1
			   or (h.status = 'CONFIRMED' and (select count(*) from reservation r where r.hold_id = h.id) <> 1)
		"""

		const val I8 = """
			select 'attempt ' || attempt_id from mock_pg.payment
			group by attempt_id having sum(approval_count) > 1
		"""

		const val I9 = """
			select 'user ' || user_id || ', key ' || request_key from hold
			group by user_id, request_key having count(*) > 1
			union all
			select 'hold ' || hold_id || ', key ' || request_key from payment_attempt
			group by hold_id, request_key having count(*) > 1
		"""
	}
}
