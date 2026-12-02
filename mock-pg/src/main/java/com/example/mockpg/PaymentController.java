package com.example.mockpg;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

// 명세 11절 HTTP 형식의 결제 API. 계약의 네 응답을 모두 200으로 돌려준다. 예매 서버의 운영 코드가 쓰는 유일한 API다.
@RestController
public class PaymentController {

	private final PaymentService payments;

	public PaymentController(PaymentService payments) {
		this.payments = payments;
	}

	@PostMapping("/payments")
	public PaymentResponse pay(@RequestBody PaymentRequest request) {
		return new PaymentResponse(payments.pay(request.attemptId(), request.idempotencyKey(), request.amount()));
	}

	public record PaymentRequest(long attemptId, String idempotencyKey, long amount) {
	}

	public record PaymentResponse(PaymentService.Result result) {
	}
}
