# 테스트 안내

예약 서버(루트 모듈)의 테스트 배치, 실행 전제, 선별 실행, 동시성과 장애 복구의 검증 방법을 적는다. 어떤 테스트를 쓸 수 있는지는 명세 번호에 대응하는 것으로 한정한다. 대상은 [명세](../spec/reservation-core.md)의 전이(4절), 모의 PG 계약(11절), 테스트로 다룰 상황(12절), HTTP 인터페이스(16절)다. 테스트 이름에는 명세 번호를 넣는다.

## 1. 배치

테스트는 운영 코드와 같은 기능 패키지 아래에, 검증 방식별 하위 패키지로 둔다.

- `domain`: DB와 Spring 없이 전이 정책만 본다. 허용하는 전이와 허용하지 않는 것은 이름을 붙이고, 나머지 조합은 표로 거절을 확인한다.
- `integration`: 실제 PostgreSQL에서 저장 묶음, 요청 식별, 순서를 정해 재현하는 상황, 장애 지점을 본다.
- `concurrency`: 실제 PostgreSQL과 스레드로 락과 원자적 전이를 본다.
- `contract`: PG 호출 인터페이스(`PaymentGateway`)의 계약을 가짜 구현과 HTTP 구현에 같은 테스트로 돌린다.
- `web`: HTTP 응답 코드 대응, 헤더 검사, 조회 응답을 본다.

현재 클래스와 사례 수는 다음과 같다(25개 클래스, 585건).

- 루트: `IsolationLevelTest`(1, 명세 8절 격리 수준)
- `common.web`: `HeaderResponseMappingTest`(3)
- `train.integration`: `SeatLayoutTest`(1)
- `train.web`: `AvailableSeatsTest`(2), `SeatQueryTest`(3)
- `hold.integration`: `HoldCreationTest`(17), `HoldReleaseTest`(5)
- `hold.concurrency`: `ConcurrentHoldTest`(140), `SeatInsertLockWaitTest`(2)
- `hold.web`: `HoldQueryTest`(6), `HoldResponseMappingTest`(15), `MissingHeaderTest`(2)
- `payment.domain`: `DecideTest`(264, 선점과 결제 시도의 전이 표)
- `payment.integration`: `PaymentTest`(8), `RecoveryTest`(5), `RestartRecoveryTest`(1), `HttpPaymentConnectionTest`(1)
- `payment.concurrency`: `ConcurrentPaymentTest`(80)
- `payment.contract`: `FakePaymentGatewayContractTest`(8), `HttpPaymentGatewayContractTest`(8), `HttpPaymentGatewayTest`(3), `HttpPaymentGatewayAwaitTest`(1). 두 계약 테스트는 추상 클래스 `PaymentGatewayContractTest`를 상속한다.
- `payment.web`: `PaymentResponseMappingTest`(7), `CoroutinePaymentConnectionTest`(1)
- `reservation.integration`: `MyReservationsTest`(1)

두 기능에 걸친 테스트는 참조 방향(결제 → 선점)을 따라 결제 쪽에 둔다. 선점과 결제 시도의 전이 표(`DecideTest`)가 그 예다.

테스트 공용 코드는 `support` 아래에 둔다.

- `support.clock`: `TestClock`과 그 빈 설정. 시각은 테스트가 정하고, 실제 시간이 흐르기를 기다리지 않는다.
- `support.concurrency`: `runConcurrently`(모든 스레드를 준비시킨 뒤 한 번에 출발시키고 결과와 예외를 모은다), `LockWaitObserver`(다른 연결이 테스트의 락을 기다리는지 `pg_stat_activity`와 `pg_blocking_pids()`로 본다).
- `support.invariant`: `InvariantCheck`. 불변 조건(명세 6절) 가운데 DB에 남은 값으로 확인할 수 있는 것을 한 번에 검사한다. 통합 테스트와 동시성 테스트 끝에 부른다.
- `support.fixture`: `saveTrainWithSeats`(좌석 번호 목록과 등급별 단가로 열차와 좌석을 만든다), `PgTestControl`(PG의 결과 지정, 장애 설정, 승인 횟수 확인).
- `support.container`: `TestcontainersConfiguration`(PostgreSQL), `MockPgContainersConfiguration`(예약 서버 DB, 모의 PG, 모의 PG의 DB).

루트의 `TestTrainReservationSpringApplication`과 `LocalSeedData`는 테스트가 아니라 `:bootTestRun`의 진입점과 초기 데이터다.

## 2. 실행 전제

- Docker가 실행 중이어야 한다. 테스트마다 `postgres:18` 컨테이너를 띄운다.
- `./gradlew test`는 먼저 `:mock-pg:bootJar`로 모의 PG 실행 파일을 만든다. HTTP 구현의 테스트(`HttpPaymentGatewayContractTest`, `HttpPaymentConnectionTest`, `CoroutinePaymentConnectionTest`)는 그 파일을 `eclipse-temurin:25-jre` 컨테이너에 복사해 띄운다. 처음 실행할 때 이미지를 내려받는다.
- `HttpPaymentGatewayTest`와 `HttpPaymentGatewayAwaitTest`는 테스트 안의 로컬 HTTP 서버로 연결 실패, 늦은 헤더, 조금씩 오는 본문, 해석하지 못하는 본문을 만든다. 실제 시간을 기다리고 걸린 시간을 확인하는 예외적인 테스트다.
- 테스트 설정(`src/test/resources/config/application.yaml`)은 만료 작업과 복구 작업의 자동 실행을 끈다. 테스트는 `HoldExpirationJob.run()`과 `PaymentRecoveryJob.run()`을 직접 부른다.
- 테스트 메서드의 트랜잭션 롤백에 기대지 않는다. 테스트마다 전용 열차를 만들거나 데이터를 지운다.

## 3. 실행 명령

아래는 Git Bash 기준이다. PowerShell에서는 `.\gradlew.bat`을 쓴다.

```bash
./gradlew test                    # 전체
./gradlew test --rerun-tasks      # 결과 캐시를 무시하고 전체를 다시 실행
./gradlew :test --tests "com.example.trainreservation.hold.integration.HoldCreationTest"
```

패키지와 검증 방식으로 고를 수 있다. 아래 세 명령은 2026-12-13에 실행해 사례 수를 확인했다.

- `./gradlew :test --tests "com.example.trainreservation.hold.*"`: 7개 클래스, 187건
- `./gradlew :test --tests "*.concurrency.*"`: 3개 클래스, 222건
- `./gradlew :test --tests "com.example.trainreservation.payment.contract.*"`: 4개 클래스, 20건

앞의 `:`는 루트 모듈만 고른다. 모의 PG 모듈에는 테스트가 없다.

결과는 `build/test-results/test/*.xml`에 클래스마다 남는다. 실패·오류·건너뜀 수는 각 파일의 `testsuite` 요소에 있다.

### 테스트에서 SQL 확인

락을 다루는 코드는 실제로 실행된 문장을 SQL 로그로 확인한다. 테스트에는 명령줄 인자를 줄 수 없으므로 환경 변수로 로그 수준을 올리고, 결과 캐시를 피하려고 `--rerun`을 붙인다.

```bash
LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_JDBC_CORE=debug \
SPRING_APPLICATION_JSON='{"logging.level.org.hibernate.SQL":"debug"}' \
./gradlew :test --tests "com.example.trainreservation.hold.integration.HoldCreationTest" --rerun
```

- `JdbcTemplate`의 문장은 패키지 단위 이름(`LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_JDBC_CORE`)으로 켠다.
- `org.hibernate.SQL`은 환경 변수 이름으로 주면 소문자로 바뀌어 대문자가 섞인 로거 이름과 맞지 않는다. 그래서 `SPRING_APPLICATION_JSON`으로 준다.
- 선점 행 잠금은 로그에 `for no key update of h`로 나온다.

## 4. 동시성과 장애 복구의 검증

### 순서로 재현할 것과 스레드로 재현할 것

명세 12절의 상황마다 재현 방식을 하나로 정한다.

- 순서를 정해 호출: 거절 사유, 요청 키 재전송과 충돌, 만료 후의 확정 실패, 이전 시도의 늦은 응답, 장애 지점 등. 서비스의 단계 메서드(`PaymentCommandService.begin`, `requestPg`, `applyResult`)를 따로 불러 단계 사이에 다른 동작을 끼운다.
- 스레드로 동시 실행: 같은 좌석·겹치는 좌석 집합의 동시 선점, 같은 사용자의 동시 선점, 같은 요청 키의 동시 요청, 결제 시작과 만료 작업, 최초 PG 호출과 복구 재요청 등. `@RepeatedTest(20)`으로 반복한다.
- 락 대기를 확인하며 순서를 통제: 좌석 연결의 삽입에서 기다린 선점 생성(`SeatInsertLockWaitTest`).

### 스레드 테스트

- 워커 스레드마다 실제 트랜잭션을 만든다.
- 동시 출발 장치(`runConcurrently`)를 쓰고, 대기 시간으로 타이밍을 맞추지 않는다.
- 개별 결과가 아니라 DB에 남은 값과 `InvariantCheck`로 판정한다. 워커의 예외가 0건인지도 확인한다.
- 보호 장치(락, 고유 제약 등)를 뺀 변형에서 실패하는 것을 먼저 확인해 기록한다. 변형은 작업 트리에서 적용해 실행하고 되돌리며 커밋하지 않는다.

### 락 대기를 확인하는 테스트

테스트가 연 트랜잭션이 락을 쥔 채, 별도의 자동 커밋 연결에서 아래가 모두 보일 때 다음 단계로 간다. 제한 시간은 실패 판정용이다.

- 기다리는 연결이 그 애플리케이션 호출의 연결이다.
- 그 연결의 `pg_blocking_pids()`에 테스트가 락을 쥔 연결의 PID가 있다.
- 기다리는 문장이 기대한 문장(좌석 연결의 삽입)이다.

### PG 장애와 복구

- 가짜 구현은 `PgTestControl`로 결과(승인, 거절, 처리 중)와 장애(연결 불가, 응답 유실)를 정한다. 응답 유실은 PG에 기록을 남긴 뒤 응답 없음을 돌려준다.
- 복구는 `PaymentRecoveryJob.run()`을 직접 부르고, 같은 PG 멱등 키로 승인 1회와 예약 1건이 되는지 `PgTestControl.approvalCount`와 DB로 확인한다.
- 서버 재시작은 `RestartRecoveryTest`가 컨테이너를 직접 띄우고 애플리케이션 컨텍스트 둘을 차례로 만들고 닫아 재현한다.
- 프로세스를 강제 종료하는 실험과 부하 측정은 테스트가 아니라 실험 절차다. [실험 문서](../experiments/README.md)에 있고 `./gradlew build`에 들어가지 않는다.
