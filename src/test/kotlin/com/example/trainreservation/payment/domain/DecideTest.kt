package com.example.trainreservation.payment.domain

import com.example.trainreservation.hold.domain.HoldEvent
import com.example.trainreservation.hold.domain.HoldEvent.Cancel
import com.example.trainreservation.hold.domain.HoldEvent.Expire
import com.example.trainreservation.hold.domain.HoldSnapshot
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.domain.HoldStatus.ACTIVE
import com.example.trainreservation.hold.domain.HoldStatus.CANCELLED
import com.example.trainreservation.hold.domain.HoldStatus.CONFIRMED
import com.example.trainreservation.hold.domain.HoldStatus.EXPIRED
import com.example.trainreservation.hold.domain.HoldStatus.PAYING
import com.example.trainreservation.hold.domain.HoldTransitionDecision
import com.example.trainreservation.hold.domain.HoldTransitionPolicy
import com.example.trainreservation.hold.domain.StockEffect
import com.example.trainreservation.hold.domain.StockEffect.CONFIRM
import com.example.trainreservation.hold.domain.StockEffect.NONE
import com.example.trainreservation.hold.domain.StockEffect.RELEASE
import com.example.trainreservation.payment.domain.PaymentAttemptStatus.FAILED
import com.example.trainreservation.payment.domain.PaymentAttemptStatus.PENDING
import com.example.trainreservation.payment.domain.PaymentAttemptStatus.SUCCEEDED
import com.example.trainreservation.payment.domain.PaymentAttemptStatus.UNKNOWN
import com.example.trainreservation.payment.domain.PaymentEvent.ApplyResult
import com.example.trainreservation.payment.domain.PaymentEvent.StartPayment
import com.example.trainreservation.payment.domain.PaymentResult.APPROVED
import com.example.trainreservation.payment.domain.PaymentResult.DECLINED
import com.example.trainreservation.payment.domain.PaymentResult.INDETERMINATE
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

// 선점 전이(H3 만료, H4 취소)는 HoldTransitionPolicy가, 결제 전이(H2 결제 시작, 결과 반영)는 PaymentTransitionPolicy가 판단한다.
// 사건마다 해당 정책을 불러 결과를 한 형태(Outcome)로 맞춘 뒤 같은 전이표로 확인한다.
class DecideTest {

    // 판정 시각을 만료 시각 기준으로 셋으로 나눈다. AT은 명세 1절의 "만료 후"에 속하는 경계값이다.
    enum class TimeCase { BEFORE, AT, AFTER }

    // 두 정책의 판단을 비교하려고 맞춘 형태. 선점 정책의 전이는 결제 시도를 바꾸지 않아 attempt가 null이다.
    sealed interface Outcome {
        data class Transition(val hold: HoldStatus, val attempt: PaymentAttemptStatus?, val stock: StockEffect) :
            Outcome
        data object NoChange : Outcome
        data object Rejected : Outcome
    }

    // 기대값: 정확한 전이, 또는 전이가 아닌 결과의 종류.
    sealed interface Expected {
        data class Is(val transition: Outcome.Transition) : Expected
        data object IsNoChange : Expected
        data object IsRejected : Expected
    }

    data class Case(
        val name: String,
        val hold: HoldStatus,
        val attempt: PaymentAttemptStatus?,
        // HoldEvent 또는 PaymentEvent. 표시 이름에 사건 이름이 그대로 들어가게 원래 값을 담는다.
        val event: Any,
        val times: Set<TimeCase>,
        val expected: Expected,
    ) {
        override fun toString() = name
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("namedCases")
    fun `명세 4절 H2~H7, P1~P6, 허용하지 않는 것`(case: Case) {
        for (time in case.times) {
            val decision = decide(case.hold, case.attempt, case.event, at(time))
            val label = "${case.name} / 판정 시각 $time"
            when (val expected = case.expected) {
                is Expected.Is -> assertEquals(expected.transition, decision, label)
                Expected.IsNoChange -> assertEquals(Outcome.NoChange, decision, label)
                Expected.IsRejected -> assertEquals(Outcome.Rejected, decision, label)
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("otherCombinations")
    fun `명세 4절 허용하지 않는 것 - 나머지 조합은 전이하지 않는다`(case: Case) {
        val time = case.times.single()
        val decision = decide(case.hold, case.attempt, case.event, at(time))
        if (decision is Outcome.Transition) fail("${case.name} / 판정 시각 $time: 전이하면 안 되는데 $decision")
    }

    companion object {
        private val EXPIRES_AT: Instant = Instant.parse("2026-12-01T10:05:00Z")
        private const val CURRENT_ID = 1L
        private const val OTHER_ID = 2L

        private val ALL = TimeCase.entries.toSet()
        private val BEFORE = setOf(TimeCase.BEFORE)
        private val AFTER_OR_AT = setOf(TimeCase.AT, TimeCase.AFTER)

        private fun at(time: TimeCase): Instant = when (time) {
            TimeCase.BEFORE -> EXPIRES_AT.minusNanos(1)
            TimeCase.AT -> EXPIRES_AT
            TimeCase.AFTER -> EXPIRES_AT.plusNanos(1)
        }

        // 현재 시도가 있으면 그 ID는 CURRENT_ID다. 선점 정책에는 결제 시도의 상태를 넘기지 않는다.
        private fun decide(hold: HoldStatus, attempt: PaymentAttemptStatus?, event: Any, now: Instant): Outcome =
            when (event) {
                is HoldEvent -> when (val d = HoldTransitionPolicy.decide(HoldSnapshot(hold, EXPIRES_AT), event, now)) {
                    is HoldTransitionDecision.Transition -> Outcome.Transition(d.holdStatus, null, d.stockEffect)
                    HoldTransitionDecision.NoChange -> Outcome.NoChange
                    is HoldTransitionDecision.Rejected -> Outcome.Rejected
                }

                is PaymentEvent -> {
                    val snapshot = PaymentSnapshot(hold, EXPIRES_AT, attempt?.let { CURRENT_ID }, attempt)
                    when (val d = PaymentTransitionPolicy.decide(snapshot, event, now)) {
                        is PaymentTransitionDecision.Transition ->
                            Outcome.Transition(d.holdStatus, d.attemptStatus, d.stockEffect)

                        PaymentTransitionDecision.NoChange -> Outcome.NoChange

                        is PaymentTransitionDecision.Rejected -> Outcome.Rejected
                    }
                }

                else -> error("알 수 없는 사건: $event")
            }

        private fun result(r: PaymentResult, id: Long = CURRENT_ID) = ApplyResult(id, r)

        private fun to(hold: HoldStatus, attempt: PaymentAttemptStatus?, stock: StockEffect) =
            Expected.Is(Outcome.Transition(hold, attempt, stock))

        private val terminals = listOf(CONFIRMED, EXPIRED, CANCELLED)

        // 명세 6절 I4와 전이표에서 나올 수 있는 (선점 상태, 현재 시도 상태)만 만든다.
        private val validSnapshots: List<Pair<HoldStatus, PaymentAttemptStatus?>> = listOf(
            ACTIVE to null, ACTIVE to FAILED,
            PAYING to PENDING, PAYING to UNKNOWN,
            CONFIRMED to SUCCEEDED,
            EXPIRED to null, EXPIRED to FAILED,
            CANCELLED to null, CANCELLED to FAILED,
        )

        private val allEvents: List<Any> = listOf(StartPayment, Expire, Cancel) +
            PaymentResult.entries.flatMap { listOf(result(it), result(it, OTHER_ID)) }

        private val allowed: List<Case> = listOf(
            Case("H2·P1 결제 시작", ACTIVE, null, StartPayment, BEFORE, to(PAYING, PENDING, NONE)),
            Case("H2·P1 결제 실패 뒤 재결제", ACTIVE, FAILED, StartPayment, BEFORE, to(PAYING, PENDING, NONE)),
            Case("H3 만료 처리", ACTIVE, null, Expire, AFTER_OR_AT, to(EXPIRED, null, RELEASE)),
            Case("H3 결제 실패 뒤 만료 처리", ACTIVE, FAILED, Expire, AFTER_OR_AT, to(EXPIRED, null, RELEASE)),
            Case("H4 취소", ACTIVE, null, Cancel, ALL, to(CANCELLED, null, RELEASE)),
            Case("H4 결제 실패 뒤 취소", ACTIVE, FAILED, Cancel, ALL, to(CANCELLED, null, RELEASE)),
            Case(
                "H5·P2 승인 성공 반영(만료 후에도 확정)",
                PAYING,
                PENDING,
                result(APPROVED),
                ALL,
                to(CONFIRMED, SUCCEEDED, CONFIRM),
            ),
            Case("H5·P5 UNKNOWN 뒤 승인 성공 반영", PAYING, UNKNOWN, result(APPROVED), ALL, to(CONFIRMED, SUCCEEDED, CONFIRM)),
            Case("H6·P3 확정 실패 반영(만료 전)", PAYING, PENDING, result(DECLINED), BEFORE, to(ACTIVE, FAILED, NONE)),
            Case("H6·P6 UNKNOWN 뒤 확정 실패 반영(만료 전)", PAYING, UNKNOWN, result(DECLINED), BEFORE, to(ACTIVE, FAILED, NONE)),
            Case(
                "H7·P3 확정 실패 반영(만료 후, 경계 포함)",
                PAYING,
                PENDING,
                result(DECLINED),
                AFTER_OR_AT,
                to(EXPIRED, FAILED, RELEASE),
            ),
            Case(
                "H7·P6 UNKNOWN 뒤 확정 실패 반영(만료 후)",
                PAYING,
                UNKNOWN,
                result(DECLINED),
                AFTER_OR_AT,
                to(EXPIRED, FAILED, RELEASE),
            ),
            Case("P4 결과 불명", PAYING, PENDING, result(INDETERMINATE), ALL, to(PAYING, UNKNOWN, NONE)),
        )

        private val disallowed: List<Case> = buildList {
            add(
                Case(
                    "4절 UNKNOWN에서 다시 결과 불명이면 상태 변경 없음",
                    PAYING,
                    UNKNOWN,
                    result(INDETERMINATE),
                    ALL,
                    Expected.IsNoChange,
                ),
            )
            add(Case("H2 조건 불충족: 판정 시각이 만료 시각과 같으면 만료 후", ACTIVE, null, StartPayment, AFTER_OR_AT, Expected.IsRejected))
            add(Case("H3 조건 불충족: 만료 전", ACTIVE, null, Expire, BEFORE, Expected.IsRejected))
            for (hold in terminals) {
                val attempt = if (hold == CONFIRMED) SUCCEEDED else null
                add(Case("허용하지 않는 것: 종료 상태 $hold 에서 결제 시작", hold, attempt, StartPayment, ALL, Expected.IsRejected))
                add(Case("허용하지 않는 것: 종료 상태 $hold 에서 만료 처리", hold, attempt, Expire, ALL, Expected.IsRejected))
                for (r in PaymentResult.entries) {
                    add(Case("허용하지 않는 것: 종료 상태 $hold 에 결과 $r 반영", hold, attempt, result(r), ALL, Expected.IsNoChange))
                }
            }
            add(Case("허용하지 않는 것: 종료 상태 CONFIRMED 취소", CONFIRMED, SUCCEEDED, Cancel, ALL, Expected.IsRejected))
            add(Case("허용하지 않는 것: 종료 상태 EXPIRED 취소", EXPIRED, null, Cancel, ALL, Expected.IsRejected))
            add(Case("5절 이미 취소된 선점의 재취소", CANCELLED, null, Cancel, ALL, Expected.IsNoChange))
            add(
                Case(
                    "허용하지 않는 것: ACTIVE에서 CONFIRMED로 바로 갈 수 없음",
                    ACTIVE,
                    FAILED,
                    result(APPROVED),
                    ALL,
                    Expected.IsRejected,
                ),
            )
            for (attempt in listOf(PENDING, UNKNOWN)) {
                add(
                    Case(
                        "허용하지 않는 것: 만료 작업은 PAYING($attempt)을 건드리지 않음",
                        PAYING,
                        attempt,
                        Expire,
                        AFTER_OR_AT,
                        Expected.IsRejected,
                    ),
                )
                add(Case("허용하지 않는 것: PAYING($attempt)은 취소할 수 없음", PAYING, attempt, Cancel, ALL, Expected.IsRejected))
                add(
                    Case(
                        "허용하지 않는 것: PAYING($attempt)에 새 결제 시도 불가",
                        PAYING,
                        attempt,
                        StartPayment,
                        BEFORE,
                        Expected.IsRejected,
                    ),
                )
                for (r in PaymentResult.entries) {
                    add(
                        Case(
                            "12절 이전 시도의 늦은 응답 $r (현재 $attempt)",
                            PAYING,
                            attempt,
                            result(r, OTHER_ID),
                            ALL,
                            Expected.IsNoChange,
                        ),
                    )
                }
            }
            add(
                Case(
                    "12절 승인 반영 뒤 타임아웃 처리: 확정 결과를 되돌리지 않음",
                    CONFIRMED,
                    SUCCEEDED,
                    result(INDETERMINATE),
                    ALL,
                    Expected.IsNoChange,
                ),
            )
        }

        @JvmStatic
        fun namedCases(): List<Case> = allowed + disallowed

        @JvmStatic
        fun otherCombinations(): List<Case> {
            fun matches(c: Case, hold: HoldStatus, attempt: PaymentAttemptStatus?, event: Any, time: TimeCase) =
                c.hold == hold && c.attempt == attempt && c.event == event && time in c.times

            val combos = validSnapshots.flatMap { (hold, attempt) ->
                allEvents.flatMap { event ->
                    TimeCase.entries
                        .filter { time -> allowed.none { matches(it, hold, attempt, event, time) } }
                        .map { time ->
                            Case("$hold / $attempt / $event", hold, attempt, event, setOf(time), Expected.IsRejected)
                        }
                }
            }
            assertTrue(combos.isNotEmpty())
            return combos
        }
    }
}
