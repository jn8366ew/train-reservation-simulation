# 좌석 지정 모델 ERD

열차 한 편의 좌석과 구매자의 선점은 `hold_seat`로 연결된다. 한 좌석에 여러 선점 이력이 남을 수 있지만, 현재 그 좌석을 점유하는 연결은 최대 하나다.

![좌석 지정 모델의 테이블과 1:M·1:1 관계](erd-ratios.svg)

## 좌석 점유와 반환

- `seat`의 `(train_id, car, no)`가 열차 안의 좌석을 식별한다. 예를 들어 A1은 A호차 1번이다.
- `hold.seats`는 요청한 좌석 수다. 각 좌석 번호는 `hold_seat`를 거쳐 `seat`에서 확인한다. `hold.amount`는 선점할 때 좌석별 요금을 합산한 금액이다.
- `hold_seat`의 부분 고유 인덱스는 `active = true`인 행에만 `seat_id`의 유일성을 적용한다. 취소·만료 시 연결을 비활성화하고, 예매 확정 시에는 활성 상태로 유지한다.

## 요청과 결제의 중복 방지

| 제약 또는 참조 | 역할 |
|---|---|
| `hold (user_id, request_key)` 고유 | 같은 구매자가 같은 키로 재요청해도 선점은 한 건만 생성된다. |
| `payment_attempt (hold_id, request_key)` 고유 | 같은 선점의 결제 재요청을 기존 시도와 연결한다. |
| `hold.current_attempt_id` → `payment_attempt.id` | 선점에 속한 여러 시도 중 현재 결과를 반영할 시도를 가리킨다. 결제 시작 전에는 비어 있다. |
| `payment_attempt.pg_idempotency_key` 고유 | 복구 작업이 같은 결제를 다시 요청할 때 최초 호출의 키를 사용한다. |
| `reservation.hold_id` 고유 | 한 선점에 예약을 두 건 이상 만들 수 없다. |

가상 결제 게이트웨이는 별도 스키마의 `mock_pg.payment`에 멱등 키와 승인 결과를 기록한다. 예약 서버의 결제 시도와는 PG 멱등 키로 대응하며, 두 스키마 사이에 외래 키는 없다.

[선점과 결제 상태 전이도](state-transition.md) · [스키마 변경 이력](../../src/main/resources/db/migration/) · [README로 돌아가기](../../README.md#2-시스템-아키텍처)
