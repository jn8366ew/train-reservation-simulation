package com.example.trainreservation.support.invariant

import com.example.trainreservation.config.HoldProperties
import com.example.trainreservation.payment.gateway.FakePaymentGateway
import com.example.trainreservation.payment.gateway.PaymentGateway
import org.springframework.boot.test.context.TestComponent
import org.springframework.jdbc.core.JdbcTemplate
import kotlin.test.fail

// 작업 규칙 6절: 불변 조건은 공용 검사 하나로 만들어 통합 테스트와 동시성 테스트 끝에 실행한다.
// DB에 남은 값만으로 확인할 수 있는 것만 담는다. I3, I5, I7은 변경 이력이 필요해 여기서 다루지 않는다.
// I7은 구조로 지킨다. 다시 한 반환이 다른 선점의 좌석을 풀지 않는다는 것은 12절 반환 뒤 이력 테스트가 본다. 그 테스트 끝의 I1이 결과를 함께 확인한다.
// I8은 모의 PG 테이블을 직접 읽는다. 애플리케이션 코드가 아니라 테스트 확인 수단이라 허용된다(명세 11절).
@TestComponent
class InvariantCheck(
    private val jdbc: JdbcTemplate,
    private val properties: HoldProperties,
    private val gateway: PaymentGateway,
) {

    // I8은 가짜 구현의 mock_pg.payment를 읽는다. HTTP 구현에서는 이 테이블이 늘 비어 있어 확인 없이 통과하므로 checkI8 = false로 부른다(ADR 0006 감수한 것).
    // 기본값은 확인이다. 기존 테스트가 실수로 I8을 건너뛰지 않게 하기 위해서다.
    fun assertAll(checkI8: Boolean = true) {
        // 반대로 HTTP 테스트가 인자를 빼먹으면 빈 테이블을 읽고 통과하므로 막는다.
        check(!checkI8 || gateway is FakePaymentGateway) { "HTTP 구현에서는 I8을 확인할 수 없다. checkI8 = false로 부른다." }
        val violations = buildList {
            addAll(query("I1 (가)", I1_SEAT_ROWS))
            addAll(query("I1 (나)", I1_ONE_ACTIVE_PER_SEAT))
            addAll(query("I1 (다)", I1_LINK_COUNT))
            addAll(query("I1 (라)", I1_ACTIVE_BY_STATUS))
            addAll(query("I1 (마)", I1_SAME_TRAIN))
            addAll(query("I2", I2, properties.userSeatLimit))
            addAll(query("I4", I4))
            addAll(query("I6", I6))
            if (checkI8) addAll(query("I8", I8))
            addAll(query("I9", I9))
            addAll(query("I10", I10))
        }
        if (violations.isNotEmpty()) fail("불변 조건 위반:\n" + violations.joinToString("\n"))
    }

    private fun query(name: String, sql: String, vararg args: Any): List<String> =
        jdbc.queryForList(sql, String::class.java, *args).map { "$name: $it" }

    private companion object {
        // 명세 6절 I1. 다섯 조건을 따로 질의해 어느 것이 깨졌는지 위반 메시지에 남긴다.
        // (가) 공용 검사는 DB의 열차 전부를 보므로, 테스트가 만드는 열차는 모두 총 좌석 수만큼 좌석 행을 가져야 한다.
        const val I1_SEAT_ROWS = """
			select 'train ' || t.id from train t
			where (select count(*) from seat s where s.train_id = t.id) <> t.total_seats
		"""

        // (나) DB의 부분 고유 인덱스도 강제한다.
        const val I1_ONE_ACTIVE_PER_SEAT = """
			select 'seat ' || seat_id from hold_seat
			where active
			group by seat_id having count(*) > 1
		"""

        // (다) 상태와 무관하다. 반환 뒤에도 연결을 지우지 않는다.
        const val I1_LINK_COUNT = """
			select 'hold ' || h.id from hold h
			where (select count(*) from hold_seat hs where hs.hold_id = h.id) <> h.seats
		"""

        const val I1_ACTIVE_BY_STATUS = """
			select 'hold ' || h.id || ', seat ' || hs.seat_id from hold_seat hs
			join hold h on h.id = hs.hold_id
			where hs.active <> (h.status in ('ACTIVE', 'PAYING', 'CONFIRMED'))
		"""

        const val I1_SAME_TRAIN = """
			select 'hold ' || h.id || ', seat ' || s.id from hold_seat hs
			join hold h on h.id = hs.hold_id
			join seat s on s.id = hs.seat_id
			where s.train_id <> h.train_id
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

        // 명세 6절 I10. 저장된 금액과 그 선점에 연결된 모든 좌석의 등급별 단가 합을 대조한다.
        // 상태와 무관하다. 반환 뒤에도 좌석 연결이 남으므로(I1 (다)) 활성 여부로 거르지 않는다.
        // 등급 값의 유효성은 V3의 CHECK가 보장한다(I11). case에 else를 두지 않아 두 등급 밖의 값에 단가를 지어내지 않는다.
        const val I10 = """
			select 'hold ' || h.id from hold h
			join train t on t.id = h.train_id
			where h.amount <> (
			    select coalesce(sum(case s.grade when 'FIRST' then t.first_class_unit_price
			                                     when 'STANDARD' then t.unit_price end), 0)
			    from hold_seat hs join seat s on s.id = hs.seat_id
			    where hs.hold_id = h.id
			)
		"""
    }
}
