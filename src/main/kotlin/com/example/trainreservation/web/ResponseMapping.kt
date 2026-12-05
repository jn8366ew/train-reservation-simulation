package com.example.trainreservation.web

import com.example.trainreservation.hold.CancelRejection
import com.example.trainreservation.hold.Hold
import com.example.trainreservation.hold.HoldCancellation
import com.example.trainreservation.hold.HoldCreation
import com.example.trainreservation.hold.HoldRejection
import com.example.trainreservation.hold.HoldStatus
import com.example.trainreservation.hold.PaymentAttemptStatus
import com.example.trainreservation.payment.PaymentOutcome
import com.example.trainreservation.payment.PaymentRejection
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import java.time.Instant

// 명세 16절의 응답 코드 표를 이 파일 한곳에서 옮긴다. 서버 없이 테스트할 수 있게 순수 함수로 둔다.

enum class HeaderRejection { MISSING_USER_ID, MISSING_REQUEST_KEY, INVALID_HEADER }

data class ErrorBody(val code: String)

data class HoldBody(val holdId: Long, val trainId: Long, val seats: Int, val status: HoldStatus, val expiresAt: Instant)

// 명세 16절: 결제 시작의 응답은 결제 시도의 현재 상태를 담는다.
data class PaymentBody(val status: PaymentAttemptStatus)

// 명세 16절: 첫 응답과 재전송의 코드는 같다.
fun holdCreationResponse(result: HoldCreation): ResponseEntity<Any> = when (result) {
	is HoldCreation.Created -> reply(HttpStatus.CREATED, holdBody(result.hold))
	is HoldCreation.Existing -> reply(HttpStatus.CREATED, holdBody(result.hold))
	is HoldCreation.Rejected -> when (result.reason) {
		HoldRejection.INVALID_SEATS -> reject(HttpStatus.BAD_REQUEST, result.reason.name)
		HoldRejection.TRAIN_NOT_FOUND -> reject(HttpStatus.NOT_FOUND, result.reason.name)
		HoldRejection.NOT_ENOUGH_SEATS, HoldRejection.USER_LIMIT_EXCEEDED -> reject(HttpStatus.CONFLICT, result.reason.name)
		HoldRejection.REQUEST_KEY_CONFLICT -> reject(HttpStatus.UNPROCESSABLE_CONTENT, result.reason.name)
		HoldRejection.SEAT_STORE_UNAVAILABLE -> reject(HttpStatus.SERVICE_UNAVAILABLE, result.reason.name)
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
	is HoldCancellation.Cancelled -> reply(HttpStatus.OK, holdBody(result.hold))
	is HoldCancellation.Unchanged -> reply(HttpStatus.OK, holdBody(result.hold))
	is HoldCancellation.Rejected -> when (result.reason) {
		CancelRejection.HOLD_NOT_FOUND, CancelRejection.NOT_OWNER -> reject(HttpStatus.NOT_FOUND, HOLD_NOT_FOUND)
		CancelRejection.NOT_CANCELLABLE -> reject(HttpStatus.CONFLICT, result.reason.name)
	}
}

fun headerRejectionResponse(rejection: HeaderRejection): ResponseEntity<Any> =
	reject(HttpStatus.BAD_REQUEST, rejection.name)

fun trainNotFoundResponse(): ResponseEntity<Any> = reject(HttpStatus.NOT_FOUND, HoldRejection.TRAIN_NOT_FOUND.name)

// 명세 16절: 재고 저장소를 쓸 수 없거나 믿을 수 없음(Redis 방식). 잔여 조회가 쓴다.
fun seatStoreUnavailableResponse(): ResponseEntity<Any> =
	reject(HttpStatus.SERVICE_UNAVAILABLE, HoldRejection.SEAT_STORE_UNAVAILABLE.name)

private const val HOLD_NOT_FOUND = "HOLD_NOT_FOUND"

private fun holdBody(hold: Hold) = HoldBody(hold.id!!, hold.trainId, hold.seats, hold.status, hold.expiresAt)

private fun reply(status: HttpStatus, body: Any): ResponseEntity<Any> = ResponseEntity.status(status).body(body)

private fun reject(status: HttpStatus, code: String): ResponseEntity<Any> = ResponseEntity.status(status).body(ErrorBody(code))
