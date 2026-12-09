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
import com.example.trainreservation.hold.SeatView
import com.example.trainreservation.train.SeatGrade
import com.example.trainreservation.payment.PaymentOutcome
import com.example.trainreservation.payment.PaymentRejection
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import java.time.Instant

// 명세 16절의 응답 코드 표를 이 파일 한곳에서 옮긴다. 서버 없이 테스트할 수 있게 순수 함수로 둔다.

enum class HeaderRejection { MISSING_USER_ID, MISSING_REQUEST_KEY, INVALID_HEADER }

data class ErrorBody(val code: String)

// 명세 16절: seats는 좌석 번호 목록이고 좌석 수는 따로 주지 않는다. amount는 선점에 저장된 금액이다.
data class HoldBody(
	val holdId: Long,
	val trainId: Long,
	val seats: List<String>,
	val amount: Long,
	val status: HoldStatus,
	val expiresAt: Instant,
)

// 명세 16절 좌석 조회: 좌석마다 번호, 등급, 가격, 상태만 준다. 점유자와 결제 진행 상태는 주지 않는다.
enum class SeatAvailability { AVAILABLE, UNAVAILABLE }

data class SeatBody(val seat: String, val grade: SeatGrade, val price: Long, val status: SeatAvailability)

data class SeatsBody(val trainId: Long, val seats: List<SeatBody>)

// 명세 16절: 결제 시작의 응답은 결제 시도의 현재 상태를 담는다.
data class PaymentBody(val status: PaymentAttemptStatus)

// 명세 16절: 첫 응답과 재전송의 코드는 같다.
fun holdCreationResponse(result: HoldCreation): ResponseEntity<Any> = when (result) {
	is HoldCreation.Created -> reply(HttpStatus.CREATED, holdBody(result.hold, result.seats))
	is HoldCreation.Existing -> reply(HttpStatus.CREATED, holdBody(result.hold, result.seats))
	is HoldCreation.Rejected -> when (result.reason) {
		HoldRejection.INVALID_SEATS -> reject(HttpStatus.BAD_REQUEST, result.reason.name)
		HoldRejection.TRAIN_NOT_FOUND -> reject(HttpStatus.NOT_FOUND, result.reason.name)
		HoldRejection.SEAT_TAKEN, HoldRejection.USER_LIMIT_EXCEEDED -> reject(HttpStatus.CONFLICT, result.reason.name)
		HoldRejection.REQUEST_KEY_CONFLICT -> reject(HttpStatus.UNPROCESSABLE_CONTENT, result.reason.name)
	}
}

fun paymentResponse(result: PaymentOutcome): ResponseEntity<Any> = when (result) {
	PaymentOutcome.Confirmed -> reply(HttpStatus.OK, PaymentBody(PaymentAttemptStatus.SUCCEEDED))
	PaymentOutcome.Failed -> reply(HttpStatus.OK, PaymentBody(PaymentAttemptStatus.FAILED))
	is PaymentOutcome.Checking -> reply(HttpStatus.ACCEPTED, PaymentBody(result.status))
	is PaymentOutcome.Rejected -> when (result.reason) {
		// 명세 16절: 소유자 아님도 대상 없음과 같은 404다. 남의 선점이 있다는 것을 드러내지 않게 사유 코드도 같다.
		PaymentRejection.HOLD_NOT_FOUND, PaymentRejection.NOT_OWNER -> reject(HttpStatus.NOT_FOUND, HOLD_NOT_FOUND)
		PaymentRejection.NOT_PAYABLE -> reject(HttpStatus.CONFLICT, result.reason.name)
	}
}

fun cancellationResponse(result: HoldCancellation): ResponseEntity<Any> = when (result) {
	is HoldCancellation.Cancelled -> reply(HttpStatus.OK, holdBody(result.hold, result.seats))
	is HoldCancellation.Unchanged -> reply(HttpStatus.OK, holdBody(result.hold, result.seats))
	is HoldCancellation.Rejected -> when (result.reason) {
		CancelRejection.HOLD_NOT_FOUND, CancelRejection.NOT_OWNER -> reject(HttpStatus.NOT_FOUND, HOLD_NOT_FOUND)
		CancelRejection.NOT_CANCELLABLE -> reject(HttpStatus.CONFLICT, result.reason.name)
	}
}

// 명세 16절: 단건 조회는 선점 생성의 성공 응답과 같은 항목이다. 소유자 아님도 대상 없음과 같은 404, 같은 사유 코드다.
fun holdLookupResponse(result: HoldLookup): ResponseEntity<Any> = when (result) {
	is HoldLookup.Found -> reply(HttpStatus.OK, holdBody(result.hold, result.seats))
	is HoldLookup.Rejected -> when (result.reason) {
		LookupRejection.HOLD_NOT_FOUND, LookupRejection.NOT_OWNER -> reject(HttpStatus.NOT_FOUND, HOLD_NOT_FOUND)
	}
}

// seats가 null이면 열차가 없다.
fun seatsResponse(trainId: Long, seats: List<SeatView>?): ResponseEntity<Any> {
	if (seats == null) return trainNotFoundResponse()
	val body = seats.map { seat ->
		val status = if (seat.available) SeatAvailability.AVAILABLE else SeatAvailability.UNAVAILABLE
		SeatBody(seat.number.toString(), seat.grade, seat.price, status)
	}
	return reply(HttpStatus.OK, SeatsBody(trainId, body))
}

fun headerRejectionResponse(rejection: HeaderRejection): ResponseEntity<Any> =
	reject(HttpStatus.BAD_REQUEST, rejection.name)

fun trainNotFoundResponse(): ResponseEntity<Any> = reject(HttpStatus.NOT_FOUND, HoldRejection.TRAIN_NOT_FOUND.name)

private const val HOLD_NOT_FOUND = "HOLD_NOT_FOUND"

// 명세는 좌석 순서를 정하지 않는다. 같은 선점이 늘 같은 순서로 보이게 생성·재전송·취소 모두 호차 → 번호의 숫자 오름차순으로 준다.
private fun holdBody(hold: Hold, seats: List<SeatNumber>) =
	HoldBody(hold.id!!, hold.trainId, seats.sorted().map { it.toString() }, hold.amount, hold.status, hold.expiresAt)

private fun reply(status: HttpStatus, body: Any): ResponseEntity<Any> = ResponseEntity.status(status).body(body)

private fun reject(status: HttpStatus, code: String): ResponseEntity<Any> = ResponseEntity.status(status).body(ErrorBody(code))
