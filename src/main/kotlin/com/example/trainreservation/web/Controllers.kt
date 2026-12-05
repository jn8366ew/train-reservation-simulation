package com.example.trainreservation.web

import com.example.trainreservation.hold.HoldCreation
import com.example.trainreservation.hold.HoldRejection
import com.example.trainreservation.hold.HoldService
import com.example.trainreservation.hold.SeatStock
import com.example.trainreservation.hold.SeatStoreUnavailableException
import com.example.trainreservation.payment.PaymentService
import com.example.trainreservation.payment.ReservationQueryService
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice

// 명세 16절의 헤더 이름
const val USER_ID_HEADER = "X-User-Id"
const val REQUEST_KEY_HEADER = "Idempotency-Key"

// 수량이 없으면 null로 받아 서비스가 INVALID_SEATS로 거절하게 한다(명세 16절 400).
data class HoldRequest(val seats: Int?)

data class TrainBody(val trainId: Long, val availableSeats: Int)

// 명세 16절: 헤더 값의 길이 상한. 컬럼 크기(varchar(100))와 같다. 넘는 값이 DB에서 500이 되지 않게 먼저 막는다.
private const val MAX_HEADER_LENGTH = 100

// 명세 16절: 헤더가 없거나 비었으면 서비스에 닿기 전에 400으로 거절한다. 사용자 ID를 먼저 본다.
// 통과한 값은 받은 문자열 그대로 쓴다(앞뒤 공백도 자르지 않는다).
private fun withHeaders(
	userId: String?,
	requestKey: String?,
	needsRequestKey: Boolean,
	handle: (userId: String, requestKey: String?) -> ResponseEntity<Any>,
): ResponseEntity<Any> {
	if (userId.isNullOrBlank()) return headerRejectionResponse(HeaderRejection.MISSING_USER_ID)
	if (needsRequestKey && requestKey.isNullOrBlank()) return headerRejectionResponse(HeaderRejection.MISSING_REQUEST_KEY)
	if (userId.length > MAX_HEADER_LENGTH || (requestKey?.length ?: 0) > MAX_HEADER_LENGTH) {
		return headerRejectionResponse(HeaderRejection.INVALID_HEADER)
	}
	return handle(userId, requestKey)
}

// 명세 16절: 수량을 읽을 수 없으면(소수, 숫자가 아닌 값) 잘못된 수량이다.
// 본문이 있는 요청은 선점 생성뿐이라 읽기 실패를 모두 INVALID_SEATS로 본다.
@RestControllerAdvice
class RequestBodyAdvice {
	@ExceptionHandler(HttpMessageNotReadableException::class)
	fun unreadable(): ResponseEntity<Any> = holdCreationResponse(HoldCreation.Rejected(HoldRejection.INVALID_SEATS))
}

@RestController
class TrainController(
	private val seatStock: SeatStock,
	private val holds: HoldService,
) {

	// 잔여 좌석 조회는 누가 묻든 답이 같아 사용자 ID를 받지 않는다.
	@GetMapping("/trains/{id}")
	fun availableSeats(@PathVariable id: Long): ResponseEntity<Any> =
		seatStock.available(id)
			?.let { ResponseEntity.ok<Any>(TrainBody(id, it)) }
			?: trainNotFoundResponse()

	// 명세 16절 503: 잔여 조회에서 재고 저장소를 쓸 수 없음(Redis 방식). 이 예외에만 건다. 일반 DB 오류는 바꾸지 않는다.
	@ExceptionHandler(SeatStoreUnavailableException::class)
	fun seatStoreUnavailable(): ResponseEntity<Any> = seatStoreUnavailableResponse()

	@PostMapping("/trains/{id}/holds")
	fun createHold(
		@PathVariable id: Long,
		@RequestHeader(USER_ID_HEADER, required = false) userId: String?,
		@RequestHeader(REQUEST_KEY_HEADER, required = false) requestKey: String?,
		@RequestBody request: HoldRequest,
	): ResponseEntity<Any> = withHeaders(userId, requestKey, needsRequestKey = true) { user, key ->
		val seats = request.seats ?: return@withHeaders holdCreationResponse(HoldCreation.Rejected(HoldRejection.INVALID_SEATS))
		holdCreationResponse(holds.create(user, id, seats, key!!))
	}
}

@RestController
class HoldController(
	private val holds: HoldService,
	private val payments: PaymentService,
) {

	@PostMapping("/holds/{id}/payments")
	fun startPayment(
		@PathVariable id: Long,
		@RequestHeader(USER_ID_HEADER, required = false) userId: String?,
		@RequestHeader(REQUEST_KEY_HEADER, required = false) requestKey: String?,
	): ResponseEntity<Any> = withHeaders(userId, requestKey, needsRequestKey = true) { user, key ->
		paymentResponse(payments.start(user, id, key!!))
	}

	@PostMapping("/holds/{id}/cancel")
	fun cancel(
		@PathVariable id: Long,
		@RequestHeader(USER_ID_HEADER, required = false) userId: String?,
	): ResponseEntity<Any> = withHeaders(userId, null, needsRequestKey = false) { user, _ ->
		cancellationResponse(holds.cancel(user, id))
	}
}

@RestController
class ReservationController(private val queries: ReservationQueryService) {

	@GetMapping("/reservations")
	fun myReservations(
		@RequestHeader(USER_ID_HEADER, required = false) userId: String?,
	): ResponseEntity<Any> = withHeaders(userId, null, needsRequestKey = false) { user, _ ->
		ResponseEntity.ok(queries.myReservations(user))
	}
}
