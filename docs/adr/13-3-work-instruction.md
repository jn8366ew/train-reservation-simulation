# 13-3 작업 지시 · 금액을 선점에 저장

- 상태: 승인(2026-12-09)
- 날짜: 2026-12-09
- 기준: ADR 0013(결정 9 금액 저장 위치), 13단계 계획 7판 3절 3번·4절 "뒤 단계에서 더하는 컬럼"·6절의 13-3·7절 7번·461행의 결제 쪽 금지, 로드맵 13단계의 13-3 줄
- 대조: 2026-12-09, `0fc9276` 시점의 저장소를 읽어 대조했다. 테스트 수는 13-2 완료 때의 `./gradlew build` 결과다(22개 클래스, 502개, 실패·오류·건너뜀 0) `[확인]`.

## 목적

선점을 만들 때 `현재 열차 단가 × 요청 좌석 수`를 `hold.amount`에 저장하고, 결제 시작은 그 값을 읽어 결제 금액으로 쓴다. 결제 쪽이 열차 단가를 직접 읽지 않게 하는 것이다.

- 등급별 단가 합은 13-6이다. 이 단계의 금액은 수량 방식 그대로 열차의 단가 하나에 좌석 수를 곱한다.
- 응답에 `amount`를 넣는 것은 13-4a다(계획 280행). 이 단계는 외부 응답을 바꾸지 않는다.
- 결제 쪽 변경을 수량 방식에서 끝내 둔다. 그러면 뒤 단계에서 결제 테스트가 깨졌을 때 원인이 좌석 쪽이라는 것이 분명하다(계획 445행).

## 이 단계에서 맞출 명세의 절

작업 규칙 1절의 과도기 규칙에 따라, "코드를 명세에 맞춘다"는 아래 문장에만 적용한다.

- 명세 9절 1단계 (232행): "결제 금액은 이때 서버가 선점에 저장된 금액을 읽어 정한다. 복구할 때 다시 계산하지 않고 저장된 금액을 보낸다." 복구는 이미 `payment_attempt.amount`를 보낸다 `[확인: RecoveryJob.kt:30]`. 바뀌는 것은 시작 쪽의 계산이다.
- 명세 8절 쓰기 트랜잭션 2번 (205행)의 일부: "선점을 저장한다. 금액을 이때 기록한다. 좌석을 확보한 뒤 금액을 다시 써넣지 않는다." 금액의 계산식("요청한 좌석의 등급별 단가 합")은 13-6에서 맞춘다.
- 명세 2절 용어 "결제 금액"(26행)의 "선점을 만들 때 … 저장하고, 이후 바뀌지 않는다". 계산식은 위와 같이 13-6에서 맞춘다.

I10(금액 = 좌석의 등급별 단가 합)의 공용 검사는 13-6이다. 이 단계에서는 공용 검사를 고치지 않는다.

## 1. 바꿀 곳 (실제 코드와 대조)

### 마이그레이션: `V4__hold_amount.sql` (새 파일)

- 형식: `bigint`. `train.unit_price`, `payment_attempt.amount`와 같다 `[확인: V1__init.sql 5행, 26행]`. Kotlin에서는 `Long`이다.
- 제약: `not null`, `check (amount >= 0)`. `payment_attempt.amount`의 제약과 같다.
- 기본값은 두지 않는다. 새 선점이 금액 없이 들어가는 것을 DB가 막게 하기 위해서다.
- 기존 행을 채우지 않는다. 한 문장이다.

  ```sql
  alter table hold add column amount bigint not null check (amount >= 0);
  ```

- V4는 테스트와 로컬 실행의 빈 DB에서 검증한다. 기존 측정 DB(`perf-pg` 컨테이너 안의 `perf` 데이터베이스)는 `v1-quantity`의 자산으로 그대로 보존하고, 좌석 버전의 측정은 같은 컨테이너의 새 데이터베이스를 쓴다(ADR 0013 결정 10).

### 엔티티: `hold/Hold.kt`

- 생성자에 `val amount: Long`을 `seats` 다음에 더한다. 기본값은 두지 않는다. 호출하는 곳이 모두 이름 붙인 인자를 쓰므로 위치는 동작에 영향이 없다 `[확인]`.
- `@Column(updatable = false)`를 단다. 명세 2절의 "이후 바뀌지 않는다"를 지키는 방식이 `expiresAt`(I3)과 같다.

### 선점 생성: `hold/ConditionalUpdateHoldCreator.kt`

단가는 바뀌지 않으므로(명세 2절) 락 없이 읽어도 된다. 읽는 자리는 (가)로 정했다(승인 때 정한 것 2번).

- **(가) 읽기 단계의 문장에서 같이 읽는다 (채택)**
  - `READ` 문장(78~87행)에 `t.unit_price`를 더한다. 이미 `left join train t`로 열차 행을 읽고 있다.
  - `HoldCreationSnapshot`에 `unitPrice: Long?`를 더한다. 열차가 없으면 `availableSeats`처럼 null이다.
  - `create`(36행)는 재전송(27행)과 열차 없음(29행) 등 기존 판정을 모두 거친 뒤, 새 선점을 저장하는 경로에서만 `단가 × 요청 좌석 수`를 계산해 `writes.create(..., amount)`로 넘긴다. 기존 선점을 돌려주는 경로는 저장된 `h.amount`를 읽는다.
  - `ConditionalUpdateWrites.create`(115행)는 금액을 매개변수로 받아 `Hold(... amount = amount ...)`로 저장한다(122~131행).
  - 문장 수와 락의 순서는 바뀌지 않는다. 좌석 방식의 명세 8절도 읽기 단계에서 좌석의 등급을 읽고 쓰기 트랜잭션의 저장에서 금액을 기록하는 구조라서, 13-6에서 계산식만 바꾸면 된다.
  - `HoldCreator` 인터페이스의 시그니처는 바뀌지 않는다. 바뀌는 것은 같은 파일 안 `ConditionalUpdateWrites.create`의 매개변수다.
- **(나) 쓰기 트랜잭션에서 저장 직전에 읽는다 (채택하지 않음)**
  - 권고 락 뒤, 저장 앞에 열차 단가를 읽는 문장 하나가 더 생긴다.
  - 행 잠금은 없지만, 쓰기 트랜잭션의 문장 순서(명세 8절 1~4번)에 없는 읽기가 들어간다.

### 기존 선점 조회

- `ConditionalUpdateHoldCreator.existingHold`(92~103행, 계획의 95~106행이 13-2 뒤 3행 당겨졌다):
  - `READ`에 `h.amount as hold_amount`를 더한다.
  - 사본에 `amount = row.getLong("hold_amount")`를 넣는다.
  - 이 사본은 재전송 응답(`HoldCreation.Existing`)에 쓰인다. 응답에는 금액이 없으므로 외부 응답은 바뀌지 않는다.
- `HoldTransactions.findExisting`(15~19행)은 `holds.findByUserIdAndRequestKey`로 JPA 엔티티를 읽는다. 컬럼이 매핑되면 저절로 읽히므로 코드는 바꾸지 않는다.
- `matchExisting`(23~25행)의 비교(열차와 수량)는 바꾸지 않는다. 금액은 열차와 수량에서 정해지므로 비교에 넣을 이유가 없다. 좌석 집합 비교는 13-4a다.

### `Hold`를 직접 만드는 네 곳 (계획 7절 7번)

| 곳 | 지금 | 바꾸는 것 |
|---|---|---|
| `web/ResponseMappingTest.kt:33` | 생성자 호출(`seats = 2`) | `amount = 100_000`을 더한다. 단언하지 않는 값이다. 테스트 열차의 단가 50,000 × 2에 맞춘다 |
| `hold/CancelLockWaitTest.kt:79` | 준비용 선점의 SQL 삽입(`seats` 1) | 열 목록에 `amount`를 더하고 `train.unitPrice`(50,000)를 매개변수로 넣는다 |
| `hold/ConditionalUpdateLockWaitTest.kt:83` | 위와 같음 | 위와 같음 |
| `ConditionalUpdateHoldCreator.existingHold` | 읽기 문장의 사본 | 위 "기존 선점 조회" |

- 두 SQL 삽입에서 금액을 상수로 적지 않고 `train.unitPrice`로 넣는다. 테스트 열차를 만든 값과 따로 놀지 않게 하기 위해서다.
- 그 밖에 `Hold(`를 부르는 곳은 쓰기 트랜잭션의 저장(123행) 하나다. `insert into hold`를 쓰는 테스트는 위 둘뿐이다 `[확인: grep]`. `perf/reset.sql` 15행도 `hold`에 넣지만 금지 범위다(4절).

### 결제 시작: `payment/PaymentTransactions.begin`

- 40~41행: 주석과 `val train = trains.findById(hold.trainId).orElseThrow()`를 지운다.
- 48행: `amount = train.unitPrice * hold.seats` → `amount = hold.amount`
- 주석은 "명세 9절 1단계: 결제 금액은 선점에 저장된 금액을 읽는다. 여기서 다시 계산하지 않는다."로 바꾼다.
- 열차를 읽는 곳이 없어지므로 생성자의 `trains: TrainRepository`(21행)와 import(11행)도 지운다 `[확인: payment/에서 TrainRepository를 쓰는 곳은 이 파일의 세 줄뿐이다]`. 계획은 "금액 한 줄"이라고 적었다. 이 둘은 그 한 줄을 바꾼 결과로 쓰이지 않게 된 것이라 함께 지운다(승인 때 정한 것 3번).
- `payment/`의 다른 파일과 이 파일의 다른 메서드는 바꾸지 않는다. 그 밖의 곳을 고쳐야 하면 재고와 결제의 경계가 새는 것이므로 멈추고 보고한다(계획 461행).

### 주석 정리 (13-2에서 남은 것)

- `hold/HoldTransactions.kt` 6행 "두 생성 방식이 함께 쓰는 트랜잭션 부분이다"는 13-2 뒤로 맞지 않는다. "선점 생성의 기존 선점 판정을 새 트랜잭션에서 하는 부분이다"로 고친다. 주석만 고친다.
- `SeatStock.kt` 7행은 판정대로 13-4a에서 고친다. 이 단계에서는 손대지 않는다.

## 2. 테스트

새 테스트는 없다. 작업 규칙 3절 1번의 목록은 "없음"이다.

- 바뀌는 테스트 코드는 1절의 세 곳(`ResponseMappingTest` 생성자, 락 대기 테스트 둘의 SQL 삽입)뿐이다. 모두 컴파일되거나 `not null` 제약을 지나기 위한 입력이고, 기대값·단언·본문의 흐름은 바꾸지 않는다.
- 테스트 수는 22개 클래스, 502개 그대로다.
- 결제·복구 테스트는 고치지 않는다. 특히 아래는 이 단계 뒤에도 같은 값으로 통과해야 한다.
  - `payment/PaymentTest.kt:82`: `assertEquals(100_000, attempt.amount)`. 열차 단가 50,000 × 2석이다. 이제 `hold.amount`를 거쳐 나온다.
  - `payment/RecoveryTest.kt:140~153`: "같은 PG 멱등 키에 다른 내용". 저장된 시도의 금액을 바꾼 뒤 복구하면, 복구는 `payment_attempt.amount`를 보낸다. 선점의 금액을 다시 읽지 않는다는 것이 명세 9절과 맞다.

### 테스트로 잡히지 않는 것 (알고 두는 것)

- `begin`이 `hold.amount`를 읽는지, 예전처럼 `단가 × 좌석 수`로 계산하는지는 이 단계의 테스트로 구분되지 않는다. 수량 방식에서는 두 값이 늘 같기 때문이다 `[추론]`.
- 이 구분은 13-6의 "혼합 등급의 금액" 사례(명세 12절, 특등 A1 + 일반 F1 = 80,000원)가 잡는다. 그 사례에서는 `단가 × 좌석 수`가 80,000이 아니다.
- 이 단계에서는 아래 확인으로 대신한다(6절).
  - `payment/`에 `unitPrice`, `TrainRepository`가 남지 않는다(grep).
  - `PaymentTest`를 SQL 로그와 함께 돌려 결제 시작 트랜잭션에 `train` 조회가 없고, 선점 저장의 `insert into hold`에 `amount` 열이 있는 것을 본다.
- 이 단계만을 위해 금액 검사를 공용 검사에 넣지 않는다. I10은 좌석 기준의 식이라 좌석 연결이 생기는 13-4a 뒤, 13-6에서 넣는다.

## 3. 허용 범위와 금지 범위

허용:

- `src/main/resources/db/migration/V4__hold_amount.sql` 새로 만들기
- `hold/Hold.kt`의 `amount` 필드
- `hold/ConditionalUpdateHoldCreator.kt`의 읽기 문장, 스냅샷, `existingHold`, `ConditionalUpdateWrites.create`의 금액 매개변수와 저장
- `payment/PaymentTransactions.kt`의 `begin` 금액 줄, 그 주석, 쓰이지 않게 된 `trains` 필드와 import
- `hold/HoldTransactions.kt` 6행 주석
- 테스트 세 곳의 입력(1절 표)
- 로드맵 13-3 기록, 이 작업 지시의 상태

금지:

- 외부 응답의 변경. `HoldBody`, `ResponseMapping`, `Controllers`는 바꾸지 않는다. `amount` 응답은 13-4a다.
- 등급별 단가, `train.first_class_unit_price`, 시드 단가(13-6)
- 좌석 방식의 구현: `HoldCreator` 시그니처, 좌석 연결 쓰기, `matchExisting`의 비교(13-4a)
- `InvariantCheck`의 변경(I10은 13-6)
- 판정 순서, 권고 락, 저장·합계·차감의 순서, `HoldService`, `TrainRowSeatStock`의 변경
- `payment/`에서 1절에 적은 것 밖의 변경. `RecoveryJob`, `PaymentService`, `CoroutinePaymentService`, PG 구현, `PaymentAttempt`가 해당한다.
- 남는 테스트의 기대값·단언 수정, 새 테스트 추가
- V1~V3 수정
- `perf/` 수정. `perf/reset.sql`의 `hold` 삽입이 V4부터 맞지 않는 것은 로드맵 533행에 이미 적혀 있고, 13-8에서 고친다.
- 명세, ADR, 실험 문서, 작업 규칙 수정
- 의존성 추가와 버전 변경
- `git push`, 브랜치, tag, 이미 만든 커밋의 수정
- Docker 볼륨과 측정용 컨테이너(`perf-pg`, `perf-redis`)를 손으로 만들거나 지우는 것

금지 범위의 것을 고쳐야 한다고 판단되면 고치지 말고 멈추고 보고한다.

## 4. 알고 두는 것

- **`perf/reset.sql` 15행:** `amount` 없이 `hold`에 넣으므로 V4 뒤의 main DB에서는 실패한다. 계획 411행의 `[추론]`이 이 단계에서 사실이 된다. 측정은 빌드에 들어가지 않고, 13-8에서 고친다.
- **`perf-pg`:** 안의 기존 `perf` 데이터베이스는 보존한다. 이 단계에서 그 DB에 붙이지 않는다(ADR 0013 결정 10).
- **단가 불변의 전제:** 금액을 읽기 단계에서 읽든 쓰기 트랜잭션에서 읽든, 단가가 바뀌지 않는다는 전제(명세 2절 용어, I10의 단서)에 기댄다. 단가를 바꾸는 코드는 없다 `[확인]`.

## 5. 완료 기준

- `./gradlew build`가 두 모듈에서 성공한다.
- 루트 `:test`는 22개 클래스, 502개, 실패·오류·건너뜀 각 0이다. 수가 다르면 차이를 설명하기 전에는 완료로 보지 않는다.
- **외부 응답이 바뀌지 않는다.** 응답 형식을 정하는 코드(`ResponseMapping.kt`, `Controllers.kt`)의 diff가 없다. 응답을 검증하는 기존 테스트(`ResponseMappingTest`의 응답 코드, `AvailableSeatsTest`, `MissingHeaderTest`, `MyReservationsTest`)가 기대값을 고치지 않고 통과한다.
- **기존 결제·복구 테스트가 기대값을 고치지 않고 통과한다.** `payment/` 아래 테스트 파일의 diff가 없다. `PaymentTest`의 금액 100,000도 그대로다.
- `payment/` 아래 main 코드에 `unitPrice`와 `TrainRepository`가 없다.
- 결제 시작 트랜잭션에 `train` 조회가 없고, 선점 저장의 `insert into hold`에 `amount`가 들어 있다. SQL 로그로 확인한다.
- `ddl-auto: validate`가 V4와 `Hold.amount`의 조합에서 통과한다. 컨텍스트 시작과 전체 테스트의 통과로 본다.
- `:bootTestRun`이 V4를 적용하고 떠서 시드 로그를 낸다.
- 로드맵 13-3에 기록이 있고 `[x]`다.

## 6. 검증 명령

- 빌드와 전체 테스트: `./gradlew build`
- 테스트 수: `build/test-results/test/*.xml`의 `testsuite`에서 클래스 수, `tests` 합, `failures`, `errors`, `skipped`를 센다.
- 결제 쪽 참조: `grep -rn "unitPrice\|TrainRepository" src/main/kotlin/com/example/trainreservation/payment`의 결과가 없다.
- 응답과 결제 테스트의 diff: `git diff --stat -- src/main/kotlin/com/example/trainreservation/web src/test/kotlin/com/example/trainreservation/payment`의 결과가 없다.
- SQL 로그: `./gradlew :test --tests "com.example.trainreservation.payment.PaymentTest" -Dlogging.level.org.hibernate.SQL=debug` 같은 방식으로 로그를 남긴다. 결제 시작 구간에 `from train`이 없고, `insert into hold`에 `amount`가 있는지 본다. 테스트 코드와 설정 파일은 바꾸지 않는다. 시스템 속성이 테스트 JVM에 전달되지 않으면 명령줄 인자로 넘기는 다른 방법을 쓰고, 그 방법을 보고한다.
- 실행 확인: `./gradlew :bootTestRun --args='--server.port=0'`. Flyway의 V4 적용 로그와 시드 로그(`초기 열차`)를 보고 끈다. Testcontainers 컨테이너가 정리됐는지 본다.

## 7. 작업 순서

새 테스트가 없으므로 작업 규칙 3절의 "의도한 실패"는 따로 만들지 않는다. 다만 V4와 엔티티를 먼저 넣으면 테스트 세 곳이 실패한다. 이것을 확인하고 기록한다.

1. V4와 `Hold.amount`를 넣는다.
2. 생성의 저장, 읽기 문장과 `existingHold`, `ResponseMappingTest`의 `Hold(...)` 입력을 맞춘다. 이 셋을 먼저 맞추지 않으면 테스트 소스의 컴파일이 먼저 실패한다.
3. 락 대기 테스트 둘(`CancelLockWaitTest`, `ConditionalUpdateLockWaitTest`)을 실행해 준비용 SQL이 `amount`의 `not null` 위반으로 실패하는지 확인하고 기록한다. "Hold를 직접 만드는 곳"이 실제로 영향을 받는다는 확인이다.
4. 두 SQL에 `train.unitPrice`를 넣고 두 테스트의 통과를 확인한다.
5. `PaymentTransactions.begin`을 고친다.
6. `HoldTransactions` 주석을 고친다.
7. 5절과 6절의 확인을 실행한다.
8. 로드맵을 고친다.

## 8. 커밋 단위

- 커밋은 하나다. V4, 엔티티, 생성, 결제 시작, 테스트 입력, 주석, 로드맵 기록, 이 작업 지시를 담는다.
- 커밋 메시지에 도구 표시를 넣지 않는다(작업 규칙 4절).

## 9. 멈추고 보고할 조건

- 결제·복구 테스트가 하나라도 실패할 때. 다시 돌려 통과시키고 넘어가지 않고, 테스트와 오류를 그대로 보고한다. 원인은 확인한 범위까지만 적는다.
- 응답을 검증하는 테스트가 실패할 때
- 남는 테스트의 기대값이나 단언을 고쳐야 할 때
- `payment/`에서 1절 밖의 곳을 고쳐야 할 때
- 1절에 없는 곳에서 `Hold`를 만들거나 `hold`에 넣는 코드가 나올 때
- `ddl-auto: validate`가 V4와 매핑의 조합을 받지 않을 때
- 명세나 계획과 다른 판단이 필요할 때

## 10. 보고 항목 (작업 규칙 8절)

1. 바꾼 파일과 요약
2. 명세 번호와 테스트의 대응: 새 테스트는 없다. 맞춘 명세 문장(9절 1단계, 8절 2번의 기록 시점)과, 그것을 지키는지 지금 보는 테스트(`PaymentTest`, `RecoveryTest`)
3. 실행한 명령과 결과: 두 모듈의 빌드, 루트 `:test`의 클래스·테스트·실패·오류·건너뜀, grep, diff, SQL 로그의 해당 줄, `:bootTestRun`의 V4 적용과 시드 로그
4. 추측했거나 임의로 정한 것
5. 명세나 ADR의 변경 제안
6. 읽기 안내: `V4__hold_amount.sql` → `Hold.kt` → `ConditionalUpdateHoldCreator.kt` → `PaymentTransactions.kt`

그 밖에 붙일 것:

- 7절 3번에서 확인한 실패(락 대기 테스트 둘의 `not null` 위반)
- 작업 트리가 깨끗한지(`git status`)

## 승인 때 정한 것 (2026-12-09)

1. V4는 백필 없이 한 문장으로 쓴다: `alter table hold add column amount bigint not null check (amount >= 0);`. 기본값은 두지 않는다. 기존 `perf` DB는 보존하고, V4는 테스트와 로컬 실행용 빈 DB에서 검증한다(ADR 0013 결정 10).
2. 단가 조회는 (가)다. 기존 읽기 문장에서 `t.unit_price`를 함께 읽는다. 재전송과 열차 없음 등 기존 판정을 거친 뒤, 새 선점을 저장하는 경로에서만 `단가 × 요청 좌석 수`를 계산해 쓰기 트랜잭션에 넘긴다. 기존 선점을 돌려줄 때는 저장된 `h.amount`를 읽는다. 판정 순서와 락 순서는 유지한다.
3. `PaymentTransactions.begin`은 `hold.amount`를 쓴다. 열차 조회와, 그 결과 쓰이지 않게 되는 `trains: TrainRepository` 필드·import·주석까지 정리한다. 복구는 기존처럼 `payment_attempt.amount`를 쓴다.
4. 7절의 검증 순서: 생성·조회 코드와 `ResponseMappingTest` 입력을 먼저 맞춘 뒤, 락 대기 테스트 둘을 실행해 준비용 SQL의 `not null` 위반을 확인하고, 두 SQL에 `train.unitPrice`를 넣어 통과를 확인한다.
5. 최종 보고에는 두 모듈의 빌드 결과와 루트 `:test` 22개 클래스·502건의 결과를 구분해 적는다. SQL 로그에서 선점 INSERT에 `amount`가 포함된 것과 결제 시작 구간의 열차 조회가 사라진 것을 확인한다.
6. 커밋은 하나로 하고 승인된 작업 지시와 로드맵 기록을 담는다.
