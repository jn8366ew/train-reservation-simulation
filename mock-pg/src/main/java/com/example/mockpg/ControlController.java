package com.example.mockpg;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// 명세 11절 HTTP 형식의 제어용 API 넷. 테스트만 쓴다. 결제 API와 경로를 나눈다(ADR 0006).
@RestController
public class ControlController {

	private final PaymentService payments;

	public ControlController(PaymentService payments) {
		this.payments = payments;
	}

	@PutMapping("/control/outcome")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void setOutcome(@RequestBody OutcomeRequest request) {
		payments.setOutcome(request.outcome());
	}

	@PutMapping("/control/failure")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void setFailure(@RequestBody FailureRequest request) {
		payments.setFailure(request.failure());
	}

	@PostMapping("/control/payments/{idempotencyKey}/complete")
	public ResponseEntity<Void> complete(@PathVariable String idempotencyKey, @RequestBody CompleteRequest request) {
		if (!payments.complete(idempotencyKey, request.approved())) {
			return ResponseEntity.status(HttpStatus.CONFLICT).build();
		}
		return ResponseEntity.noContent().build();
	}

	@GetMapping("/control/attempts/{attemptId}/approval-count")
	public ApprovalCountResponse approvalCount(@PathVariable long attemptId) {
		return new ApprovalCountResponse(payments.approvalCount(attemptId));
	}

	public record OutcomeRequest(PaymentService.Outcome outcome) {
	}

	public record FailureRequest(PaymentService.Failure failure) {
	}

	public record CompleteRequest(boolean approved) {
	}

	public record ApprovalCountResponse(int count) {
	}
}
