package com.example.trainreservation.support

import com.example.trainreservation.hold.ReservationProperties
import com.example.trainreservation.payment.FakePaymentGateway
import com.example.trainreservation.payment.PaymentGateway
import org.springframework.boot.test.context.TestComponent
import org.springframework.jdbc.core.JdbcTemplate
import kotlin.test.fail

// 작업 규칙 6절: 불변 조건은 공용 검사 하나로 만들어 통합 테스트와 동시성 테스트 끝에 실행한다.
// DB에 남은 값만으로 확인할 수 있는 것만 담는다. I3, I5, I7은 변경 이력이 필요해 여기서 다루지 않는다.
// I7은 반환이 중복되면 I1이 깨지므로 I1이 대신 잡는다.
// I8은 모의 PG 테이블을 직접 읽는다. 애플리케이션 코드가 아니라 테스트 확인 수단이라 허용된다(명세 11절).
@TestComponent
class InvariantCheck(
	private val jdbc: JdbcTemplate,
	private val properties: ReservationProperties,
	private val gateway: PaymentGateway,
) {

	// I8은 가짜 구현의 mock_pg.payment를 읽는다. HTTP 구현에서는 이 테이블이 늘 비어 있어 확인 없이 통과하므로 checkI8 = false로 부른다(ADR 0006 감수한 것).
	// 기본값은 확인이다. 기존 테스트가 실수로 I8을 건너뛰지 않게 하기 위해서다.
	fun assertAll(checkI8: Boolean = true) {
		// 반대로 HTTP 테스트가 인자를 빼먹으면 빈 테이블을 읽고 통과하므로 막는다.
		check(!checkI8 || gateway is FakePaymentGateway) { "HTTP 구현에서는 I8을 확인할 수 없다. checkI8 = false로 부른다." }
		val violations = buildList {
			addAll(query("I1", I1))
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

	private companion object {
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
