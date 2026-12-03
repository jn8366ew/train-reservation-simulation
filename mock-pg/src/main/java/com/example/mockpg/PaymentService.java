package com.example.mockpg;

import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

// 명세 11절 계약(M1~M6, M10)을 지키는 결제 처리와 테스트용 확인 수단. 동작은 예매 서버 안의 가짜 구현과 같다(ADR 0006).
// 트랜잭션을 따로 열지 않는다. 문장마다 바로 커밋되므로, 처리 중으로 넣은 행이 결과를 정하기 전에 다른 요청에 보인다(M4).
@Service
public class PaymentService {

	// 결과 지정의 값. 이름은 명세 11절 HTTP 형식의 outcome이다.
	public enum Outcome { APPROVE, DECLINE, PROCESSING }

	// 결제 응답의 값. 이름은 명세 11절 HTTP 형식의 result다.
	public enum Result { APPROVED, DECLINED, PROCESSING, REQUEST_ERROR }

	// 장애 설정의 값. 이름은 명세 11절 HTTP 형식의 failure다.
	public enum Failure { NONE, UNREACHABLE, RESPONSE_LOST }

	private final JdbcTemplate jdbc;

	// 명세 11절: 결과 지정은 전역이고 바꿀 때까지 이어진다. 메모리에 두며 기본값은 승인이다.
	private volatile Outcome nextOutcome = Outcome.APPROVE;

	// 명세 11절, ADR 0007: 장애 설정도 전역이고 바꿀 때까지 이어진다. 메모리에 두며 기본값은 장애 없음이다.
	private volatile Failure failure = Failure.NONE;

	public PaymentService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public void setOutcome(Outcome outcome) {
		this.nextOutcome = outcome;
	}

	public void setFailure(Failure failure) {
		this.failure = failure;
	}

	// 장애 설정은 결제 API만 읽는다. 그래서 제어용 API에는 적용되지 않는다(명세 11절).
	public Failure failure() {
		return failure;
	}

	public Result pay(long attemptId, String idempotencyKey, long amount) {
		// 명세 11절 M3: 키를 기본 키로 두고 먼저 넣는다. 같은 키를 동시에 넣으면 하나만 들어가고 나머지는 저장된 행으로 응답한다.
		// 작업 6-3b 기록: 기본 키 없이 "조회해서 없으면 넣기"로 처리하면 HTTP 계약 테스트 M3(동시 8건)가 20회 중 19회 실패했다.
		// 19회 모두 "승인 1회" 단언에서 실패했고 승인 횟수는 2~8이었다. 이 방식으로 바꾼 뒤 20회 모두 통과했다.
		int inserted = jdbc.update(
				"insert into payment (idempotency_key, attempt_id, amount, status) values (?, ?, ?, 'PROCESSING') on conflict (idempotency_key) do nothing",
				idempotencyKey, attemptId, amount);
		if (inserted == 0) {
			StoredPayment existing = find(idempotencyKey)
					.orElseThrow(() -> new IllegalStateException("모의 PG 키 " + idempotencyKey + "가 없다"));
			return respondToExisting(existing, attemptId, amount);
		}
		return decideNew(idempotencyKey);
	}

	// 명세 11절 테스트용 확인 수단: 처리 중인 요청을 승인 또는 거절로 끝낸다. 처리 중이 아니면(없는 키 포함) false다.
	public boolean complete(String idempotencyKey, boolean approved) {
		return settle(idempotencyKey, approved) > 0;
	}

	// 명세 11절 테스트용 확인 수단: 그 결제 시도에 발생한 승인 효과의 수. 기록이 없으면 0이다.
	public int approvalCount(long attemptId) {
		return jdbc.queryForObject(
				"select coalesce(sum(approval_count), 0) from payment where attempt_id = ?",
				Integer.class, attemptId);
	}

	// 새 키의 결과를 정한다. 처리 중이면 결과를 정하지 않고 행을 처리 중으로 둔다(M10).
	private Result decideNew(String idempotencyKey) {
		return switch (nextOutcome) {
			case APPROVE -> {
				settle(idempotencyKey, true);
				yield Result.APPROVED;
			}
			case DECLINE -> {
				settle(idempotencyKey, false);
				yield Result.DECLINED;
			}
			case PROCESSING -> Result.PROCESSING;
		};
	}

	// 처리 중인 행을 승인 또는 거절로 끝낸다. 갱신한 행 수를 돌려준다.
	private int settle(String idempotencyKey, boolean approved) {
		return jdbc.update(
				"update payment set status = ?, approval_count = approval_count + ? where idempotency_key = ? and status = 'PROCESSING'",
				approved ? "APPROVED" : "DECLINED", approved ? 1 : 0, idempotencyKey);
	}

	// 명세 11절 M1, M2, M4, M5: 이미 있는 키에는 저장된 행으로만 응답한다. 결과를 새로 정하지 않는다.
	private Result respondToExisting(StoredPayment row, long attemptId, long amount) {
		if (row.attemptId() != attemptId || row.amount() != amount) {
			return Result.REQUEST_ERROR;
		}
		return switch (row.status()) {
			case "PROCESSING" -> Result.PROCESSING;
			case "APPROVED" -> Result.APPROVED;
			case "DECLINED" -> Result.DECLINED;
			default -> throw new IllegalStateException("알 수 없는 모의 PG 상태: " + row.status());
		};
	}

	private Optional<StoredPayment> find(String idempotencyKey) {
		return jdbc.query(
				"select attempt_id, amount, status from payment where idempotency_key = ?",
				(rs, rowNum) -> new StoredPayment(rs.getLong("attempt_id"), rs.getLong("amount"), rs.getString("status")),
				idempotencyKey).stream().findFirst();
	}

	private record StoredPayment(long attemptId, long amount, String status) {
	}
}
