# 아키텍처

예약 서버(루트 모듈)의 패키지 구조, 쓰기 소유권, 참조 방향, 트랜잭션 경계를 적는다. 상태와 전이의 규칙은 [명세](../spec/reservation-core.md)에, 테이블과 제약은 [ERD](erd.md)에 있다.

## 1. 패키지 구조

기능별로 패키지를 나누고, 기능 안에서 역할별 하위 패키지를 둔다. 기본 패키지는 `com.example.trainreservation`이다.

```text
com.example.trainreservation
├── TrainReservationSpringApplication.kt
├── common/web          헤더 검사, 오류 응답 본문 (ErrorResponse, HeaderRejection, RequestHeaders)
├── config              설정 값과 시계 (ClockConfiguration, HoldProperties, PaymentRecoveryProperties, HttpPaymentGatewayProperties)
├── train               열차와 좌석 (조회만)
│   ├── controller      TrainController
│   ├── service         TrainQueryService
│   ├── transaction     TrainQueryTransactions
│   ├── repository      TrainRepository, TrainSeatQueryRepository
│   ├── domain          Train, Seat, SeatGrade, SeatNumber, GradeUnitPrices
│   └── dto             response(TrainResponse, SeatsResponse, SeatResponse, SeatAvailability), result(SeatResult)
├── hold                좌석 선점, 취소, 만료
│   ├── controller      HoldController, HoldMapping, HoldRequestBodyAdvice
│   ├── service         HoldCommandService, HoldQueryService
│   ├── transaction     HoldCommandTransactions, HoldQueryTransactions
│   ├── repository      HoldRepository, HoldSeatRepository, HoldCreationQueryRepository
│   ├── domain          Hold, HoldStatus, HoldTransitionPolicy, RequestedSeats, StockEffect
│   ├── dto             request, response, command, result
│   └── scheduler       HoldExpirationJob, HoldExpirationScheduler
├── payment             결제 시작, 결과 반영, 복구
│   ├── controller      BlockingPaymentController, CoroutinePaymentController, PaymentMapping
│   ├── service         PaymentCommandService, CoroutinePaymentService, PaymentRecoveryService, PaymentResults
│   ├── transaction     PaymentCommandTransactions, PaymentQueryTransactions
│   ├── repository      PaymentAttemptRepository
│   ├── domain          PaymentAttempt, PaymentAttemptStatus, PaymentResult, PaymentTransitionPolicy
│   ├── dto             response, command, result
│   ├── gateway         PaymentGateway, FakePaymentGateway, HttpPaymentGateway
│   └── scheduler       PaymentRecoveryJob, PaymentRecoveryScheduler
└── reservation         예약 생성과 내 예약 조회
    ├── controller      ReservationController
    ├── service         ReservationQueryService
    ├── transaction     ReservationCommandTransactions, ReservationQueryTransactions
    ├── repository      ReservationRepository
    ├── domain          Reservation
    └── dto             response(ReservationResponse), result(ReservationResult)
```

하위 패키지의 역할은 다음과 같다.

- `controller`: HTTP 요청을 받아 헤더를 검사하고, 요청 DTO를 Command로 바꿔 서비스를 부르고, 결과를 응답 코드와 본문으로 바꾼다. 응답 변환은 서버 없이 테스트할 수 있게 `*Mapping.kt`의 순수 함수로 둔다.
- `service`: 한 요청의 처리 순서를 조정한다. 트랜잭션을 걸지 않는다. 읽기와 쓰기를 다른 트랜잭션으로 나누거나 PG 호출을 트랜잭션 밖에 두기 위해서다.
- `transaction`: 트랜잭션 경계다. `@Transactional` 메서드는 여기에만 있다. 쓰기는 `*CommandTransactions`, 읽기는 `*QueryTransactions`(`readOnly = true`)에 둔다.
- `repository`: JPA 저장소(`*Repository` 인터페이스)와 SQL을 직접 쓰는 저장소(`NamedParameterJdbcTemplate`)다.
- `domain`: JPA 엔티티, 상태 enum, 전이 정책이다. 전이 정책은 DB와 Spring 없이 동작하는 순수 함수다.
- `dto`: 요청(`request`), 응답(`response`), 서비스 입력(`command`), 서비스와 트랜잭션의 결과(`result`)다. 엔티티는 `transaction` 밖으로 나가지 않고 `result`로 바뀌어 나간다.
- `gateway`: PG 호출 인터페이스와 두 구현이다.
- `scheduler`: 주기 작업이다. `*Job`은 테스트가 직접 부르는 진입점이고, `*Scheduler`는 설정으로 켜고 끄는 자동 실행이다.

## 2. 쓰기 소유권

테이블마다 쓰는 기능을 하나로 정한다. 다른 기능의 테이블을 바꿔야 하면 그 기능의 `*CommandTransactions` 메서드를 부른다.

- `train`, `seat`: 운영 코드에서 쓰지 않는다. Flyway 마이그레이션과 로컬 실행의 초기 데이터(테스트 코드의 `LocalSeedData`)만 넣는다.
- `hold`, `hold_seat`: 선점 기능(`HoldCommandTransactions`). 결제 결과에 따른 선점 상태 변경과 좌석 반환도 여기서 한다.
- `payment_attempt`: 결제 기능(`PaymentCommandTransactions`).
- `reservation`: 예약 기능(`ReservationCommandTransactions`).
- `mock_pg.payment`: 가짜 PG(`FakePaymentGateway`). 예약 서버의 테이블이 아니라 PG 쪽 기록을 흉내 내는 별도 스키마다.

결제 기능은 선점과 예약을 직접 바꾸지 않는다. 대신 다음 메서드를 결제 트랜잭션 안에서 부른다. 세 메서드 모두 `Propagation.MANDATORY`라서 바깥 트랜잭션 없이 부르면 예외가 난다. 혼자 커밋하면 결제 시도, 선점, 예약 가운데 일부만 바뀐 채 남을 수 있기 때문이다(명세 8절).

- `HoldCommandTransactions.lockForPayment`: 선점 행을 잠그고(`PESSIMISTIC_WRITE`, PostgreSQL에서는 `for no key update`) 결제 판정에 필요한 값을 돌려준다.
- `HoldCommandTransactions.applyPaymentTransition`: 결제 전이 정책이 정한 선점 상태와 좌석 효과를 반영한다.
- `ReservationCommandTransactions.createReservation`: 승인으로 확정될 때 예약을 한 건 만든다.

## 3. 참조 방향

### Kotlin 코드의 참조

```mermaid
flowchart LR
    payment --> hold
    payment --> reservation
    hold --> train
    train --> common[common.web]
    hold --> common
    payment --> common
    reservation --> common
```

- 결제는 선점의 `domain`(`HoldStatus`, `StockEffect`)과 `transaction`(`HoldCommandTransactions`), 예약의 `transaction`을 참조한다.
- 선점은 열차의 `domain`(`SeatNumber`, `SeatGrade`, `GradeUnitPrices`)만 참조한다.
- 반대 방향의 참조는 없다. 선점은 결제를, 열차는 선점을 모른다. 그래서 두 전이 정책 가운데 결제 시도 상태가 필요한 표(`DecideTest`)는 결제 쪽 테스트에 있다.
- 모든 기능은 `config`의 설정 값을 주입받는다. `config`와 `common.web`은 기능 패키지를 참조하지 않는다.

### SQL의 읽기

SQL 읽기는 Kotlin 참조 방향과 따로 정한다. 조회 하나를 여러 기능의 저장소 호출로 나누면 문장 수와 스냅샷이 늘기 때문에, 읽기 문장은 다른 기능의 테이블을 조인할 수 있다. 쓰기는 2절의 소유권을 따른다.

- `HoldCreationQueryRepository`: 선점 생성의 읽기 단계에서 `train`, `seat`, `hold`, `hold_seat`을 읽는다.
- `TrainSeatQueryRepository`: 잔여 좌석 수와 좌석별 점유 여부를 `train`, `seat`, `hold_seat`으로 계산한다.
- `ReservationRepository.findByUserId`: 사용자의 예약을 `reservation`과 `hold`의 조인으로 찾는다.

## 4. 트랜잭션 경계

### 선점 생성

`HoldCommandService.createHold`는 트랜잭션을 걸지 않고 아래 순서로 부른다.

1. 좌석 표기를 검사한다(DB 없음).
2. `HoldQueryTransactions.readForCreation`(읽기 전용 트랜잭션): 같은 요청 키의 기존 선점, 열차와 단가, 요청한 좌석의 id와 등급을 읽는다. 한도와 점유로는 거절하지 않는다.
3. `HoldCommandTransactions.createHold`(쓰기 트랜잭션): 사용자·열차 권고 락 → 선점 저장 → 한도 합계 → 좌석 연결 일괄 삽입. 거절이면 롤백만 표시하고 정상 반환한다.
4. 3에서 요청 키 고유 제약 위반이 나면 `HoldQueryTransactions.findByRequestKey`(새 읽기 전용 트랜잭션)로 기존 선점을 읽어 재전송인지 판정한다.

읽기와 쓰기를 별도 빈의 메서드로 두어, 읽기 연결을 돌려준 뒤에 쓰기 연결을 얻는다.

### 선점 취소와 만료

- 취소는 `HoldCommandTransactions.cancelHold` 한 트랜잭션이다. 선점 행을 잠근 뒤 소유자와 전이를 판정한다.
- 만료는 `HoldQueryTransactions.findExpiredHoldIds`로 후보를 읽고, 선점마다 `HoldCommandTransactions.expireHold`를 따로 부른다. 후보를 고른 뒤 상태가 바뀌었을 수 있으므로 잠근 뒤에 다시 판정한다.

### 결제 시작

PG 호출은 DB 트랜잭션 밖에서 한다(명세 9절). `PaymentCommandService`는 세 단계를 따로 부를 수 있게 나눠 둔다.

1. `PaymentCommandTransactions.beginPayment`: 선점 행을 잠그고, 같은 요청 키의 시도가 있으면 그 상태를 돌려준다. 없으면 결제 시도를 `PENDING`으로 저장하고 선점을 `PAYING`으로 바꿔 커밋한다.
2. `PaymentGateway.pay`: 트랜잭션 없이 PG를 호출한다. 1단계가 돌려준 시도 id, PG 멱등 키, 금액만 쓴다.
3. `PaymentCommandTransactions.applyPaymentResult`: 선점 행을 다시 잠그고, 현재 시도와 그 상태를 함께 보고 결과를 반영한다. 승인이면 결제 시도 `SUCCEEDED`, 선점 `CONFIRMED`, 예약 생성이 한 트랜잭션으로 커밋된다.

`CoroutinePaymentService`(설정 `payment.start-model=coroutine`)도 같은 두 트랜잭션 메서드를 부른다. 트랜잭션은 `Dispatchers.IO`에서 실행되는 일반 함수 안에서만 열고 닫고, PG는 `payAwait`로 스레드를 붙잡지 않고 기다린다.

### 결제 복구

`PaymentRecoveryService.recoverPayments`는 `PaymentQueryTransactions.findRecoveryTargets`로 기준 시간이 지난 `PENDING`과 모든 `UNKNOWN` 시도를 읽는다. 시도마다 저장된 PG 멱등 키와 금액으로 PG를 다시 호출하고, 결제 시작과 같은 `applyPaymentResult`로 반영한다. 새 결제 시도를 만들지 않는다.

### 조회

열차, 좌석, 선점 단건, 내 예약 조회는 각 기능의 `*QueryTransactions`의 읽기 전용 트랜잭션에서 읽는다. 행을 잠그지 않는다.

## 5. 설정으로 바꾸는 구성

- `payment.gateway`: `fake`(기본, `FakePaymentGateway`) 또는 `http`(`HttpPaymentGateway`, 별도 프로세스 모의 PG). `http`는 `payment.http.base-url`이 함께 필요하다.
- `payment.start-model`: `blocking`(기본, `BlockingPaymentController`) 또는 `coroutine`(`CoroutinePaymentController`와 `CoroutinePaymentService`). `coroutine`은 HTTP 구현에서만 쓴다.
- `reservation.expiration.enabled`, `reservation.recovery.enabled`: 만료 작업과 복구 작업의 자동 실행. 테스트에서는 끄고 `*Job.run()`을 직접 부른다.
- 시각은 `ClockConfiguration`의 `Clock` 빈에서만 읽는다. 테스트는 이 빈을 테스트 시계로 바꾼다.
