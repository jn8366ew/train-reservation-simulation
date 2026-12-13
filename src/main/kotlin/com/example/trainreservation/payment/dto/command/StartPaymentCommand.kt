package com.example.trainreservation.payment.dto.command

// 명세 2절 결제 시작의 입력. requestKey는 예매 서버의 요청 키다. PG 멱등 키와 섞어 쓰지 않는다(명세 1절, 5절).
data class StartPaymentCommand(val userId: String, val holdId: Long, val requestKey: String)
