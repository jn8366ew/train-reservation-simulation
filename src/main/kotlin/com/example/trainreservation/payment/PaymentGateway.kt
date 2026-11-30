package com.example.trainreservation.payment

// 명세 11절 요청과 응답. 애플리케이션 코드는 모의 PG에 이 인터페이스로만 접근한다.
interface PaymentGateway {
	fun pay(attemptId: Long, idempotencyKey: String, amount: Long): PgResponse
}

sealed interface PgResponse {
	data object Approved : PgResponse

	data object Declined : PgResponse

	data object Processing : PgResponse

	data object RequestError : PgResponse

	// PG 호출 타임아웃. 1차 가짜 구현은 장애 주입(5단계)이 생기면 이 응답을 바로 돌려준다.
	data object NoResponse : PgResponse
}
