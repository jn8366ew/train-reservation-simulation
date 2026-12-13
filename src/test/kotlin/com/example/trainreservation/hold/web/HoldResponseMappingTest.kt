package com.example.trainreservation.hold.web

import com.example.trainreservation.common.web.ErrorResponse
import com.example.trainreservation.hold.controller.toResponseEntity
import com.example.trainreservation.hold.domain.HoldStatus
import com.example.trainreservation.hold.dto.response.HoldResponse
import com.example.trainreservation.hold.dto.result.CancelRejection
import com.example.trainreservation.hold.dto.result.HoldCancellation
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldLookup
import com.example.trainreservation.hold.dto.result.HoldRejection
import com.example.trainreservation.hold.dto.result.HoldResult
import com.example.trainreservation.hold.dto.result.LookupRejection
import com.example.trainreservation.train.domain.SeatNumber
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.http.ResponseEntity
import java.time.Instant
import kotlin.test.assertEquals

// 서버 없이 변환 함수만 확인한다. 기대값은 명세 16절의 응답 코드 표에서 옮겼다. 선점 생성·취소·단건 조회의 것이다.
class HoldResponseMappingTest {

    // seats와 amount는 성공 응답 본문의 기대값이다. 거절 사례는 null이다.
    data class Case(
        val name: String,
        val response: ResponseEntity<Any>,
        val status: Int,
        val code: String?,
        val seats: List<String>? = null,
        val amount: Long? = null,
    ) {
        override fun toString() = name
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `16절 응답 코드 - 서비스 결과를 응답 코드와 사유 코드로 바꾼다`(case: Case) {
        assertEquals(case.status, case.response.statusCode.value())
        assertEquals(case.code, (case.response.body as? ErrorResponse)?.code)
        assertEquals(case.seats, (case.response.body as? HoldResponse)?.seats)
        assertEquals(case.amount, (case.response.body as? HoldResponse)?.amount)
    }

    companion object {
        // 순서가 섞인 좌석이다. 응답은 호차 → 번호의 숫자 오름차순이어야 한다(문자열 정렬이면 A10이 앞에 온다).
        private val hold = HoldResult(
            id = 1,
            trainId = 1,
            seats = listOf(SeatNumber('A', 10), SeatNumber('A', 2)),
            amount = 100_000,
            status = HoldStatus.ACTIVE,
            expiresAt = Instant.parse("2026-12-01T10:05:00Z"),
        )
        private val sortedSeats = listOf("A2", "A10")

        @JvmStatic
        fun cases() = listOf(
            Case("선점 생성", HoldCreation.Created(hold).toResponseEntity(), 201, null, sortedSeats, 100_000),
            Case("선점 생성 재전송", HoldCreation.Existing(hold).toResponseEntity(), 201, null, sortedSeats, 100_000),
            Case(
                "잘못된 좌석 목록",
                HoldCreation.Rejected(HoldRejection.INVALID_SEATS).toResponseEntity(),
                400,
                "INVALID_SEATS",
            ),
            Case(
                "열차 없음",
                HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND).toResponseEntity(),
                404,
                "TRAIN_NOT_FOUND",
            ),
            Case("이미 점유된 좌석", HoldCreation.Rejected(HoldRejection.SEAT_TAKEN).toResponseEntity(), 409, "SEAT_TAKEN"),
            Case(
                "1인 한도 초과",
                HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED).toResponseEntity(),
                409,
                "USER_LIMIT_EXCEEDED",
            ),
            Case(
                "같은 요청 키에 다른 내용",
                HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT).toResponseEntity(),
                422,
                "REQUEST_KEY_CONFLICT",
            ),

            Case("취소", HoldCancellation.Cancelled(hold).toResponseEntity(), 200, null, sortedSeats, 100_000),
            Case("재취소", HoldCancellation.Unchanged(hold).toResponseEntity(), 200, null, sortedSeats, 100_000),
            Case(
                "취소 선점 없음",
                HoldCancellation.Rejected(CancelRejection.HOLD_NOT_FOUND).toResponseEntity(),
                404,
                "HOLD_NOT_FOUND",
            ),
            Case(
                "취소 소유자 아님",
                HoldCancellation.Rejected(CancelRejection.NOT_OWNER).toResponseEntity(),
                404,
                "HOLD_NOT_FOUND",
            ),
            Case(
                "취소 상태상 불가",
                HoldCancellation.Rejected(CancelRejection.NOT_CANCELLABLE).toResponseEntity(),
                409,
                "NOT_CANCELLABLE",
            ),

            Case("단건 조회", HoldLookup.Found(hold).toResponseEntity(), 200, null, sortedSeats, 100_000),
            Case(
                "단건 조회 선점 없음",
                HoldLookup.Rejected(LookupRejection.HOLD_NOT_FOUND).toResponseEntity(),
                404,
                "HOLD_NOT_FOUND",
            ),
            Case(
                "단건 조회 소유자 아님",
                HoldLookup.Rejected(LookupRejection.NOT_OWNER).toResponseEntity(),
                404,
                "HOLD_NOT_FOUND",
            ),
        )
    }
}
