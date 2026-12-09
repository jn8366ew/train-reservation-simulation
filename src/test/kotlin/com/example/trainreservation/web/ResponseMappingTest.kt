package com.example.trainreservation.web

import com.example.trainreservation.hold.CancelRejection
import com.example.trainreservation.hold.Hold
import com.example.trainreservation.hold.HoldCancellation
import com.example.trainreservation.hold.HoldCreation
import com.example.trainreservation.hold.HoldLookup
import com.example.trainreservation.hold.HoldRejection
import com.example.trainreservation.hold.HoldStatus
import com.example.trainreservation.hold.LookupRejection
import com.example.trainreservation.hold.PaymentAttemptStatus
import com.example.trainreservation.hold.SeatNumber
import com.example.trainreservation.payment.PaymentOutcome
import com.example.trainreservation.payment.PaymentRejection
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.http.ResponseEntity
import java.time.Instant
import kotlin.test.assertEquals

// 서버 없이 변환 함수만 확인한다. 기대값은 명세 16절의 응답 코드 표에서 옮겼다.
class ResponseMappingTest {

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
		assertEquals(case.code, (case.response.body as? ErrorBody)?.code)
		assertEquals(case.seats, (case.response.body as? HoldBody)?.seats)
		assertEquals(case.amount, (case.response.body as? HoldBody)?.amount)
	}

	companion object {
		private val hold = Hold(
			trainId = 1,
			userId = "user-1",
			seats = 2,
			amount = 100_000,
			status = HoldStatus.ACTIVE,
			expiresAt = Instant.parse("2026-12-01T10:05:00Z"),
			requestKey = "key-1",
		).apply { id = 1 }

		// 순서가 섞인 입력이다. 응답은 호차 → 번호의 숫자 오름차순이어야 한다(문자열 정렬이면 A10이 앞에 온다).
		private val seats = listOf(SeatNumber('A', 10), SeatNumber('A', 2))
		private val sortedSeats = listOf("A2", "A10")

		@JvmStatic
		fun cases() = listOf(
			Case("선점 생성", holdCreationResponse(HoldCreation.Created(hold, seats)), 201, null, sortedSeats, 100_000),
			Case("선점 생성 재전송", holdCreationResponse(HoldCreation.Existing(hold, seats)), 201, null, sortedSeats, 100_000),
			Case("잘못된 좌석 목록", holdCreationResponse(HoldCreation.Rejected(HoldRejection.INVALID_SEATS)), 400, "INVALID_SEATS"),
			Case("열차 없음", holdCreationResponse(HoldCreation.Rejected(HoldRejection.TRAIN_NOT_FOUND)), 404, "TRAIN_NOT_FOUND"),
			Case("이미 점유된 좌석", holdCreationResponse(HoldCreation.Rejected(HoldRejection.SEAT_TAKEN)), 409, "SEAT_TAKEN"),
			Case("1인 한도 초과", holdCreationResponse(HoldCreation.Rejected(HoldRejection.USER_LIMIT_EXCEEDED)), 409, "USER_LIMIT_EXCEEDED"),
			Case("같은 요청 키에 다른 내용", holdCreationResponse(HoldCreation.Rejected(HoldRejection.REQUEST_KEY_CONFLICT)), 422, "REQUEST_KEY_CONFLICT"),

			Case("결제 SUCCEEDED", paymentResponse(PaymentOutcome.Confirmed), 200, null),
			Case("결제 FAILED", paymentResponse(PaymentOutcome.Failed), 200, null),
			Case("결제 PENDING", paymentResponse(PaymentOutcome.Checking(PaymentAttemptStatus.PENDING)), 202, null),
			Case("결제 UNKNOWN", paymentResponse(PaymentOutcome.Checking(PaymentAttemptStatus.UNKNOWN)), 202, null),
			Case("결제 선점 없음", paymentResponse(PaymentOutcome.Rejected(PaymentRejection.HOLD_NOT_FOUND)), 404, "HOLD_NOT_FOUND"),
			Case("결제 소유자 아님", paymentResponse(PaymentOutcome.Rejected(PaymentRejection.NOT_OWNER)), 404, "HOLD_NOT_FOUND"),
			Case("결제 상태상 불가", paymentResponse(PaymentOutcome.Rejected(PaymentRejection.NOT_PAYABLE)), 409, "NOT_PAYABLE"),

			Case("취소", cancellationResponse(HoldCancellation.Cancelled(hold, seats)), 200, null, sortedSeats, 100_000),
			Case("재취소", cancellationResponse(HoldCancellation.Unchanged(hold, seats)), 200, null, sortedSeats, 100_000),
			Case("취소 선점 없음", cancellationResponse(HoldCancellation.Rejected(CancelRejection.HOLD_NOT_FOUND)), 404, "HOLD_NOT_FOUND"),
			Case("취소 소유자 아님", cancellationResponse(HoldCancellation.Rejected(CancelRejection.NOT_OWNER)), 404, "HOLD_NOT_FOUND"),
			Case("취소 상태상 불가", cancellationResponse(HoldCancellation.Rejected(CancelRejection.NOT_CANCELLABLE)), 409, "NOT_CANCELLABLE"),

			Case("단건 조회", holdLookupResponse(HoldLookup.Found(hold, seats)), 200, null, sortedSeats, 100_000),
			Case("단건 조회 선점 없음", holdLookupResponse(HoldLookup.Rejected(LookupRejection.HOLD_NOT_FOUND)), 404, "HOLD_NOT_FOUND"),
			Case("단건 조회 소유자 아님", holdLookupResponse(HoldLookup.Rejected(LookupRejection.NOT_OWNER)), 404, "HOLD_NOT_FOUND"),

			Case("사용자 ID 누락", headerRejectionResponse(HeaderRejection.MISSING_USER_ID), 400, "MISSING_USER_ID"),
			Case("요청 키 누락", headerRejectionResponse(HeaderRejection.MISSING_REQUEST_KEY), 400, "MISSING_REQUEST_KEY"),
			Case("헤더 값 100자 초과", headerRejectionResponse(HeaderRejection.INVALID_HEADER), 400, "INVALID_HEADER"),
		)
	}
}
