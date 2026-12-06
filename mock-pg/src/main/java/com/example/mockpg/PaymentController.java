package com.example.mockpg;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

// 명세 11절 HTTP 형식의 결제 API. 장애 설정이 없으면 계약의 네 응답을 모두 200으로 돌려준다. 예매 서버의 운영 코드가 쓰는 유일한 API다.
// 장애 설정이 있으면 본문 없이 도달 못함(M9)은 503, 응답 유실(M8)은 504를 돌려준다(ADR 0007).
@RestController
public class PaymentController {

	private final PaymentService payments;

	// ADR 0012: 결제 응답을 늦추는 시간. 관측용 시작 설정값이고 기본은 0이다. 장애로서의 응답 지연(M7)은 아니다.
	private final Duration responseDelay;

	public PaymentController(PaymentService payments, @Value("${mock-pg.response-delay:0s}") Duration responseDelay) {
		this.payments = payments;
		this.responseDelay = responseDelay;
	}

	@PostMapping("/payments")
	public ResponseEntity<PaymentResponse> pay(@RequestBody PaymentRequest request) throws InterruptedException {
		// 요청 하나에 장애 설정을 한 번만 읽는다. 처리 도중 설정이 바뀌어도 한 요청 안에서는 같은 장애로 다룬다.
		PaymentService.Failure failure = payments.failure();
		if (failure == PaymentService.Failure.UNREACHABLE) {
			// 요청이 PG에 도달하지 못한 것과 같게 DB를 건드리지 않는다.
			return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
		}
		PaymentService.Result result = payments.pay(request.attemptId(), request.idempotencyKey(), request.amount());
		// 기록과 확정을 마친 뒤 기다린다. PaymentService는 트랜잭션을 열지 않으므로 이때 잡힌 DB 연결이 없다.
		if (!responseDelay.isZero()) {
			Thread.sleep(responseDelay);
		}
		if (failure == PaymentService.Failure.RESPONSE_LOST) {
			// 평소대로 기록하고 확정한 뒤 응답만 잃는다.
			return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).build();
		}
		return ResponseEntity.ok(new PaymentResponse(result));
	}

	public record PaymentRequest(long attemptId, String idempotencyKey, long amount) {
	}

	public record PaymentResponse(PaymentService.Result result) {
	}
}
