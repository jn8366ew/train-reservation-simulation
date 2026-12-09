package com.example.trainreservation.web

import com.example.trainreservation.hold.HoldCreation
import com.example.trainreservation.hold.HoldRejection
import com.example.trainreservation.hold.HoldService
import com.example.trainreservation.hold.SeatStock
import com.example.trainreservation.payment.CoroutinePaymentService
import com.example.trainreservation.payment.PaymentService
import com.example.trainreservation.payment.ReservationQueryService
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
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

// 명세 16절 좌석 목록. 누락은 null로 받아 INVALID_SEATS로 거절한다.
// 원소를 String?으로 받는 이유: null 원소가 형식 검증까지 와서 INVALID_SEATS가 되게 하기 위해서다. String으로 두면 null이 검사 없이 들어올 수 있다.
data class HoldRequest(val seats: List<String?>?)

data class TrainBody(val trainId: Long, val availableSeats: Int)

// 명세 16절: 헤더 값의 길이 상한. 컬럼 크기(varchar(100))와 같다. 넘는 값이 DB에서 500이 되지 않게 먼저 막는다.
private const val MAX_HEADER_LENGTH = 100

// 명세 16절: 헤더가 없거나 비었으면 서비스에 닿기 전에 400으로 거절한다. 사용자 ID를 먼저 본다. 통과하면 null이다.
// 람다를 받지 않는 함수로 둔다. suspend 컨트롤러 함수(ADR 0012)도 같은 검사를 쓰기 위해서다.
private fun headerRejection(userId: String?, requestKey: String?, needsRequestKey: Boolean): ResponseEntity<Any>? {
	if (userId.isNullOrBlank()) return headerRejectionResponse(HeaderRejection.MISSING_USER_ID)
	if (needsRequestKey && requestKey.isNullOrBlank()) return headerRejectionResponse(HeaderRejection.MISSING_REQUEST_KEY)
	if (userId.length > MAX_HEADER_LENGTH || (requestKey?.length ?: 0) > MAX_HEADER_LENGTH) {
		return headerRejectionResponse(HeaderRejection.INVALID_HEADER)
	}
	return null
}

// 통과한 값은 받은 문자열 그대로 쓴다(앞뒤 공백도 자르지 않는다).
private fun withHeaders(
	userId: String?,
	requestKey: String?,
	needsRequestKey: Boolean,
	handle: (userId: String, requestKey: String?) -> ResponseEntity<Any>,
): ResponseEntity<Any> =
	// 거절이 없으면 사용자 ID는 비어 있지 않다.
	headerRejection(userId, requestKey, needsRequestKey) ?: handle(userId!!, requestKey)

// 명세 16절: 좌석 목록을 읽을 수 없으면(배열이 아닌 값 등) 잘못된 좌석 목록이다.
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

	// 좌석 조회도 누가 묻든 답이 같아 사용자 ID를 받지 않는다(명세 16절).
	@GetMapping("/trains/{id}/seats")
	fun seats(@PathVariable id: Long): ResponseEntity<Any> = seatsResponse(id, seatStock.seats(id))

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

// 결제 시작(POST /holds/{id}/payments)은 처리 방식(ADR 0012의 payment.start-model)마다 컨트롤러가 다르다. 아래 두 컨트롤러 가운데 하나만 만든다.
@RestController
class HoldController(private val holds: HoldService) {

	@GetMapping("/holds/{id}")
	fun find(
		@PathVariable id: Long,
		@RequestHeader(USER_ID_HEADER, required = false) userId: String?,
	): ResponseEntity<Any> = withHeaders(userId, null, needsRequestKey = false) { user, _ ->
		holdLookupResponse(holds.find(user, id))
	}

	@PostMapping("/holds/{id}/cancel")
	fun cancel(
		@PathVariable id: Long,
		@RequestHeader(USER_ID_HEADER, required = false) userId: String?,
	): ResponseEntity<Any> = withHeaders(userId, null, needsRequestKey = false) { user, _ ->
		cancellationResponse(holds.cancel(user, id))
	}
}

// 지금 방식: Tomcat 스레드가 요청 하나를 끝까지 맡는다. 설정이 없으면 이 방식이다.
@RestController
@ConditionalOnProperty(name = ["payment.start-model"], havingValue = "blocking", matchIfMissing = true)
class BlockingPaymentController(private val payments: PaymentService) {

	@PostMapping("/holds/{id}/payments")
	fun startPayment(
		@PathVariable id: Long,
		@RequestHeader(USER_ID_HEADER, required = false) userId: String?,
		@RequestHeader(REQUEST_KEY_HEADER, required = false) requestKey: String?,
	): ResponseEntity<Any> = withHeaders(userId, requestKey, needsRequestKey = true) { user, key ->
		paymentResponse(payments.start(user, id, key!!))
	}
}

// ADR 0012의 coroutine 방식: suspend 함수라 Spring MVC가 비동기 처리로 넘긴다. 헤더 검사와 응답 코드 대응은 지금 방식과 같다.
@RestController
@ConditionalOnProperty(name = ["payment.start-model"], havingValue = "coroutine")
class CoroutinePaymentController(private val payments: CoroutinePaymentService) {

	@PostMapping("/holds/{id}/payments")
	suspend fun startPayment(
		@PathVariable id: Long,
		@RequestHeader(USER_ID_HEADER, required = false) userId: String?,
		@RequestHeader(REQUEST_KEY_HEADER, required = false) requestKey: String?,
	): ResponseEntity<Any> {
		headerRejection(userId, requestKey, needsRequestKey = true)?.let { return it }
		// 거절이 없으면 두 헤더 모두 비어 있지 않다.
		return paymentResponse(payments.start(userId!!, id, requestKey!!))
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
