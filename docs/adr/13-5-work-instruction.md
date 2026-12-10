# 13-5 작업 지시 · `available_seats` 제거

- 상태: 승인
- 날짜: 2026-12-10
- 기준: ADR 0013(결정 10 측정 DB와 백필), 13단계 계획 7판 4절 "스키마"(추가와 삭제를 나눈다)·6절의 13-5 줄과 표 아래 `perf/` 문장, 로드맵 13단계의 13-5 줄
- 대조: 2026-12-10, `d5c2448` 시점의 저장소를 읽어 대조했다. 테스트 수는 13-4c 후속 커밋 때의 `./gradlew build` 결과다(루트 `:test` 22개 클래스, 583개, 실패·오류·건너뜀 0) `[확인]`.

## 목적

수량 재고의 남은 흔적을 지운다. 좌석 방식(13-4a)부터 선점·반환·잔여 조회는 열차 행의 `available_seats`를 수량 재고로 사용하지 않는다. 잔여 수는 활성 좌석 연결로 계산한다. 다만 컬럼이 기본값 없는 `not null`이라, 새 열차를 저장할 때(`TrainFixture.kt:15`, 시드와 테스트 열차) 초기값은 아직 쓴다. 이 단계는 그 컬럼과, 컬럼에 기대던 코드와 초기값 쓰기를 지운다.

동작과 응답은 바뀌지 않는다. 새 규칙도 새 테스트도 없다.

## 이 단계에서 맞출 명세의 절

작업 규칙 1절의 과도기 규칙에 따라 "코드를 명세에 맞춘다"는 아래에만 적용한다.

- 2절 용어 "판매 가능 수량 (잔여 수)"(18행): 총 좌석 수에서 활성 좌석 연결 수를 뺀 값
- 8절 "락을 얻는 순서"의 "기존 선점을 바꾸는 처리는 선점 행을 먼저 잠그고 … 열차 행을 잠그지 않는다"(217행)
- 8절 "잔여 수"(220~223행)
- 16절의 잔여 좌석 조회(511행, 524행 "13단계에서 바꾸지 않는다")

13-5 뒤에는 열차 행에 잔여 수를 담는 컬럼이 없어, 위 문장과 다른 계산을 할 수 있는 저장소 자체가 없어진다.

맞추지 않는 것(뒤 단계):

- 등급별 단가(`train.first_class_unit_price`), 선점 금액의 등급별 합, 좌석 조회의 등급별 가격, 시드 단가, I10: 13-6. 13-5 동안은 지금 계산을 그대로 둔다.
  - 좌석 한 개의 가격(좌석 조회의 `price`)은 그 열차의 `train.unit_price`다.
  - 새 선점의 총액 `hold.amount`는 `train.unit_price × 요청 좌석 수`다(로드맵 568행의 13-4a 금액 기록).
  - 예: 시드 경부선(단가 59,800원)에서 A1·F1을 잡으면 좌석 조회의 가격은 좌석마다 59,800원이고, 선점 총액은 119,600원이다.
- `perf/`의 스키마 정합: 13-8(계획 6절 표 아래, 로드맵 533행)

## 1. 지금 코드와 대조

### 지우는 것

- **`train/Train.kt`** `[확인]`
  - 18행 `var availableSeats: Int`: `Train` 생성자의 필드. 읽는 곳이 없다(아래 사용처 표). 쓰는 곳은 `TrainFixture`의 생성자 호출 하나다.
  - 28~31행 `TrainRepository.findByIdForUpdate`(`@Lock(PESSIMISTIC_WRITE)`, 열차 행 잠금): main과 테스트에 호출이 0곳이다. 수량 방식의 선점 생성이 쓰던 것이고 13-2·13-4a에서 호출자가 사라졌다.
  - 33~40행 `TrainRepository.decrementIfAvailable`(조건부 UPDATE): 호출이 0곳이다. 13-4a에서 호출자가 사라졌다.
  - 위 둘이 빠지면 쓰지 않게 되는 import 넷(`LockModeType`, `Lock`, `Modifying`, `Query`)
- **스키마** `[확인]`: `V1__init.sql:4`의 `available_seats integer not null check (available_seats >= 0)`. 새 마이그레이션으로 컬럼을 지운다. 컬럼의 검사 제약(`train_available_seats_check`)은 컬럼과 함께 지워진다 `[추론: PostgreSQL의 DROP COLUMN은 그 컬럼만 참조하는 제약을 함께 지운다]`.

### 사용처(`d5c2448`에서 다시 찾음)

`grep -rn`으로 `availableSeats`, `available_seats`, `decrementIfAvailable`, `findByIdForUpdate`를 `src/`, `perf/`에서 찾았다. 대조 시점에 추적하지 않는 소스 파일은 없었다 `[확인]`.

`Train` 생성자 호출과 열차 컬럼:

| 파일 | 위치 | 사용처 수 | 13-5에서 |
|---|---|---|---|
| `src/test/.../support/TrainFixture.kt` | 15행 `Train(totalSeats = …, availableSeats = …, unitPrice = …)` | 1 | `availableSeats` 인자를 지운다 |
| `src/test/.../support/TrainFixture.kt` | 12행 주석("13-5에서 available_seats를 지울 때 이 함수만 고치도록") | 1 | 주석을 지금 상태에 맞춘다 |
| `src/main/resources/db/migration/V1__init.sql` | 4행 | 1 | 고치지 않는다(적용된 마이그레이션). V5에서 지운다 |
| main 코드의 `Train(...)` 호출 | — | 0 | — |
| 테스트의 `insert into train` SQL | — | 0 | — |

- 계획 6절과 로드맵의 "`Train(...)` 호출 77곳"은 지금 코드와 다르다. 13-1에서 `saveTrainWithSeats`를 만들고 13-4a까지 테스트가 이 도우미로 옮겨, 생성자 호출은 `TrainFixture.kt:15` 한 곳만 남았다 `[확인]`.
- `saveTrainWithSeats`의 시그니처(`trains, jdbc, seatNumbers, unitPrice`)는 바뀌지 않으므로 호출부는 고치지 않는다. 16개 파일 19곳이다 `[확인]`.

| 파일(`src/test/.../`) | 행 | 호출 수 |
|---|---|---|
| `LocalSeedData.kt`(시드) | 30, 31 | 2 |
| `hold/ConcurrentHoldTest.kt` | 194, 197 | 2 |
| `hold/HoldCreationTest.kt` | 207 | 1 |
| `hold/HoldReleaseTest.kt` | 141 | 1 |
| `hold/SeatInsertLockWaitTest.kt` | 187 | 1 |
| `payment/ConcurrentPaymentTest.kt` | 200 | 1 |
| `payment/CoroutinePaymentConnectionTest.kt` | 83 | 1 |
| `payment/HttpPaymentConnectionTest.kt` | 76 | 1 |
| `payment/MyReservationsTest.kt` | 61 | 1 |
| `payment/PaymentTest.kt` | 203 | 1 |
| `payment/RecoveryTest.kt` | 236 | 1 |
| `payment/RestartRecoveryTest.kt` | 44 | 1 |
| `train/SeatLayoutTest.kt` | 41 | 1 |
| `web/AvailableSeatsTest.kt` | 48 | 1 |
| `web/MissingHeaderTest.kt` | 51, 78 | 2 |
| `web/SeatAndHoldQueryTest.kt` | 182 | 1 |

이름은 같지만 지우지 않는 것:

| 대상 | 위치 | 사용처 수 | 이유 |
|---|---|---|---|
| `HoldRepository.findByIdForUpdate`(선점 행 잠금) | 정의 `hold/Hold.kt:44-46` | 호출 4 | 취소 `HoldService.kt:77`, 만료 `HoldService.kt:106`, 결제 시작 `PaymentTransactions.kt:28`, 결과 반영 `PaymentTransactions.kt:61`. 명세 8절 "선점 행을 먼저 잠그고" |
| 응답 필드 `TrainBody.availableSeats` | `web/Controllers.kt:30` | 1 | 명세 16절 잔여 좌석 조회의 응답. 값은 `SeatStock.available`(활성 좌석 연결) |
| 경로 함수 `TrainController.availableSeats` | `web/Controllers.kt:72` | 1 | 같은 경로의 함수 이름. 컬럼과 관계없다 |
| 테스트 도우미 `availableSeats(train)` | 6개 파일에 정의 6, 단언 35 | 41 | 모두 `seatStock.available(train.id!!)!!`(활성 좌석 연결)을 읽는다. 컬럼을 읽지 않는다 |
| `AvailableSeatsTest`의 `"availableSeats": 7` | `web/AvailableSeatsTest.kt:59` | 1 | 응답 본문의 필드 이름 |

테스트 도우미의 단언 수: `ConcurrentHoldTest` 7, `HoldCreationTest` 6, `HoldReleaseTest` 5, `ConcurrentPaymentTest` 4, `PaymentTest` 5, `RecoveryTest` 8 `[확인]`.

### 유지하는 것

- `GET /trains/{id}`의 `availableSeats`와 그 계산 `HoldSeatStock.available`(`hold/SeatStock.kt:38-46`, 총 좌석 수 − 그 열차의 활성 좌석 연결 수). `train.total_seats`는 남는다. I1 (가)(`support/InvariantCheck.kt:48-49`)도 이 컬럼을 쓴다.
- `hold.seats`(좌석 수). 1인 한도 합계(`HoldRepository.sumSeats`)와 I1 (다)가 쓴다(ADR 0013 결정 17).
- 취소·만료·결제 시작·결과 반영의 선점 행 잠금(위 표의 4곳).
- 좌석 조회의 가격과 선점 금액: 현재 열차 단가 `train.unit_price`(`HoldSeatStock.seats`, `SeatHoldCreator` 읽기 단계).
- `TrainRepository` 자체. 테스트가 `save`(`TrainFixture.kt:15`), `count`(`LocalSeedData.kt:29`)를 쓴다.

### 엔티티 필드와 컬럼을 한 커밋에서 함께 지우는 이유

`application.yaml:14`가 `ddl-auto: validate`다. 어느 한쪽만 먼저 지우면 다음처럼 실패한다.

- **컬럼만 먼저 지울 때(V5만)**: DB에 없는 엔티티 필드 `availableSeats` 때문에 스키마 검증이 실패해 애플리케이션 컨텍스트가 뜨지 않는다 `[추론: Hibernate 스키마 검증의 일반 동작. 6절의 중간 점검에서 실제로 본다]`.
- **필드만 먼저 지울 때**: 엔티티에 없는 컬럼은 검증 대상이 아니라서 스키마 검증은 통과할 수 있다. 그러나 `V1__init.sql:4`의 `available_seats`는 기본값 없는 `not null`이다. 그래서 `TrainFixture`의 새 열차 INSERT가 이 컬럼을 빼고 실행되어 not null 위반으로 실패한다 `[추론]`.

그래서 V5, `Train.kt`, `TrainFixture.kt`는 한 커밋으로 묶는다. V5만 먼저 적용하는 절차는 커밋하지 않는 중간 점검으로만 쓴다(6절). Testcontainers에서 누락 컬럼으로 실패하는 것을 확인하는 데 쓴다.

## 2. 설계

### 마이그레이션

새 파일 `src/main/resources/db/migration/V5__drop_train_available_seats.sql`:

```sql
-- 13-5(ADR 0013): 잔여 수는 총 좌석 수에서 활성 좌석 연결 수를 빼서 계산한다(명세 8절 잔여 수).
-- 수량 재고 컬럼을 지운다. 검사 제약은 컬럼과 함께 지워진다. 옮길 값이 없으므로 백필하지 않는다(결정 10).
alter table train drop column available_seats;
```

- 번호는 V5다. 지금 마지막이 `V4__hold_amount.sql`이다 `[확인]`. 계획 4절이 번호를 작업 지시에서 확정하라고 했다.
- V1은 고치지 않는다. 적용된 마이그레이션의 체크섬이 바뀌면 Flyway 검증이 실패한다.

### 엔티티와 저장소

- `Train(totalSeats, unitPrice)`만 남긴다.
- `TrainRepository`는 `JpaRepository<Train, Long>`만 남는다. 주석 두 줄(8절 열차 재고 행 락, 조건부 UPDATE 방식)도 함께 지운다.

### 테스트 도우미

- `TrainFixture.kt:15`를 `Train(totalSeats = seatNumbers.size, unitPrice = unitPrice)`로 바꾼다.
- 12행 주석은 "좌석이 필요한 테스트는 `Train(...)`을 직접 부르지 않고 이 함수를 쓴다"까지만 남기고, 13-5의 예고 부분을 지운다.

### 주석만 남은 흔적

컬럼이나 열차 잠금을 언급하는 주석이 운영 코드에 셋 있다 `[확인]`. 처리는 4절 2의 판정을 따른다.

- `hold/SeatStock.kt:37` "열차 행의 available_seats는 읽지 않는다."
- `hold/SeatStock.kt:49` "열차 행을 잠그지 않고 available_seats를 읽지 않는다."
- `payment/PaymentTransactions.kt:59` "선점 → 열차 순으로 잠그고": 13-4a부터 결과 반영은 열차 행을 잠그지 않는다. 주석만 사실과 다르다.

## 3. 테스트 목록

### 새 테스트

없다. 이 단계는 동작과 응답을 바꾸지 않는다. 대응할 새 명세 번호가 없으므로 작업 규칙 6절에 따라 쓰지 않는다.

### 그대로 통과해야 하는 기존 테스트

기대값을 고치지 않는다. 컬럼 제거가 잔여 수, 좌석 조회, 금액에 영향을 주면 아래에서 드러난다.

- `web/AvailableSeatsTest`(명세 16절 잔여 좌석 조회): `{"trainId": …, "availableSeats": 7}` STRICT
- 잔여 수를 단언하는 여섯 클래스(`HoldCreationTest`, `HoldReleaseTest`, `ConcurrentHoldTest`, `PaymentTest`, `RecoveryTest`, `ConcurrentPaymentTest`): 단언 35곳
- `train/SeatLayoutTest`(12절 시드 좌석 구성): `saveTrainWithSeats`로 만든 1,000석 열차와 I1 (가)
- `web/SeatAndHoldQueryTest`(12절 조회): 좌석 조회의 가격이 열차 단가
- `payment/PaymentTest`의 금액 100,000(`hold.amount`)
- 모든 통합·동시성 테스트 끝의 공용 검사(I1~I11 가운데 공용 검사 대상)

### 테스트 수

| 구분 | 클래스 | 테스트 |
|---|---|---|
| 13-4c 후속(`d5c2448`) | 22 | 583 |
| 추가 | 0 | 0 |
| 삭제 | 0 | 0 |
| 13-5 뒤 | 22 | 583 |

## 4. 추측했거나 임의로 정한 것과 판정

1. **마이그레이션 번호와 이름** (판정: 동의): `V5__drop_train_available_seats.sql`. 계획 4절이 작업 지시에서 정하도록 했다.
2. **주석 셋(2절 "주석만 남은 흔적")의 처리** (판정: 동의)
   - `SeatStock.kt`의 두 주석은 고친다. 컬럼이 없어지면 "읽지 않는다"는 설명이 뜻을 잃는다. `hold/`는 13-5의 허용 범위에 넣는다(주석만).
   - `PaymentTransactions.kt:59`는 고치지 않는다. 13-6 완료 기준이 "결제 쪽 코드는 13-3 뒤로 바뀌지 않았다"이고, 13-4c도 `payment/` 무변경을 확인했다. 주석 한 줄도 `payment/` diff로 잡힌다. 잘못된 잠금 설명("선점 → 열차 순으로 잠그고")이라는 사실을 로드맵 13-5 기록에 남긴다.
3. **계획 문서와 로드맵의 "77곳"** (판정: 동의)
   - 계획 7판(`13-seat-assignment-plan.md` 404행, 446행)은 기준 문서라서 보존한다.
   - 로드맵 13-5 완료 기록에 생성자 호출의 실측치(1곳, `TrainFixture.kt:15`)를 남긴다.
4. **`perf/`** (판정: 동의, 정비는 13-8 범위): 고치지 않는다. 계획 6절 표 아래와 로드맵 533행이 13-5부터 13-8 전까지 `perf/reset.sql`, `perf/invariants.sql`이 main과 맞지 않는다고 이미 적었다. 13-5 뒤에는 두 파일의 `available_seats` 문장(`reset.sql:7`, `invariants.sql:14-15, 30, 32`)이 새 스키마에서 실패한다 `[추론]`. `perf/run-all.sh`에 대해서는 460~461행이 `GET /trains/{id}` 응답의 `availableSeats` 필드를 읽는다는 것만 확인했다 `[확인]`. 13-5는 그 응답 필드를 바꾸지 않으므로 이 두 행은 영향을 받지 않는다. 스크립트의 다른 부분은 이 판단에 넣지 않는다.
5. **측정용 `perf` DB** (판정: 동의, 보존): 13-5는 측정 DB에 연결하지 않는다. 결정 10에 따라 수량 버전 `perf` DB는 보존하고, V5를 그 DB에 적용하지 않는다. `:bootRun`을 측정 DB 주소로 띄우는 일은 이 단계에 없다.

## 5. 허용 범위와 금지 범위

허용:

- 새 파일 `src/main/resources/db/migration/V5__drop_train_available_seats.sql`
- `train/Train.kt`: `availableSeats` 필드, `TrainRepository.findByIdForUpdate`, `decrementIfAvailable`, 그 주석과 쓰지 않게 된 import
- `src/test/.../support/TrainFixture.kt`: 15행의 생성자 인자, 12행 주석
- `hold/SeatStock.kt`의 37행, 49행 주석
- 로드맵 13-5의 `[x]`와 기록(생성자 호출 실측치 1곳, `PaymentTransactions.kt:59`의 잘못된 잠금 설명 포함), 이 작업 지시의 상태

금지:

- `HoldRepository.findByIdForUpdate`와 그 호출 4곳, `hold.seats`, `train.total_seats`, `train.unit_price`
- `GET /trains/{id}`의 응답(`TrainBody`, `TrainController.availableSeats`)과 `SeatStock.available`의 계산
- `payment/` 전부(주석 포함), `hold/`의 주석 두 줄 외 전부, `web/`, `mock-pg/`
- `V1`~`V4` 마이그레이션의 수정, `application.yaml`
- 등급별 가격, 좌석 조회 가격의 변경, I10(13-6)
- `perf/`, 실험 문서, 계획 문서, 명세, ADR의 수정
- 새 테스트 추가, 기존 테스트의 기대값 변경, 테스트 도우미 `availableSeats(train)`의 이름이나 내용 변경
- `saveTrainWithSeats`의 시그니처 변경(호출부 19곳을 건드리게 된다)
- 의존성 추가와 버전 변경
- `git push`, 원격 추가, 브랜치, tag, 이미 만든 커밋의 수정
- 측정 DB(`perf-pg`의 `perf`)에 연결하거나 마이그레이션을 적용하는 것, Docker 볼륨과 측정용 컨테이너를 만들거나 지우는 것

금지 범위의 것을 고쳐야 한다고 판단되면 고치지 말고 멈추고 보고한다.

## 6. 완료 기준

- **중간 점검**(커밋하지 않음). 작업 규칙 3절의 "의도한 이유로 실패"에 해당한다. 새 테스트가 없으므로 컬럼 의존을 대신 확인한다.
  1. 작업 트리에 `V5`만 먼저 더하고, `Train.kt`와 `TrainFixture.kt`는 그대로 둔 채 `./gradlew :test --rerun --tests "*AvailableSeatsTest*"`를 실행한다. Testcontainers DB에 V1~V5가 적용된다.
  2. 엔티티의 `availableSeats` 때문에 스키마 검증이 실패해 컨텍스트가 뜨지 않는 것을 확인한다. 실패 메시지(누락 컬럼 `available_seats`, 테이블 `train`)를 보고에 적는다.
  3. 다른 이유로 실패하거나 통과하면 멈추고 보고한다.
  4. 그다음 `Train.kt`, `TrainFixture.kt`를 고친다. 최종 커밋은 V5, 엔티티, 도우미를 함께 담는다(1절 "한 커밋에서 함께 지우는 이유").
- `./gradlew build`가 두 모듈에서 성공한다.
- 루트 `:test`는 22개 클래스, 583개, 실패·오류·건너뜀 각 0이다. 이 수는 `./gradlew build` 직후, SQL 로그용 선별 테스트를 돌려 `build/test-results/test/`를 덮어쓰기 전에 집계한다. 수가 다르면 차이를 설명하기 전에는 완료로 보지 않는다.
- 기존 테스트의 기대값을 고치지 않았다. `git diff --stat`에 테스트 파일은 `TrainFixture.kt`만 나온다.
- `git diff --exit-code d5c2448 -- src/main/kotlin/com/example/trainreservation/payment`가 0으로 끝난다(기준점 `d5c2448` 고정).
- 남은 사용처 검사(7절 명령, 미추적 V5 포함): `src/`에서
  - `available_seats`는 `V1__init.sql:4`와 `V5`에만 있다.
  - `decrementIfAvailable`은 없다.
  - `findByIdForUpdate`는 `hold/Hold.kt`의 정의 하나와 호출 4곳뿐이다.
  - `availableSeats`는 `TrainBody`, `TrainController.availableSeats`, 테스트 도우미 `availableSeats(train)`, `AvailableSeatsTest`의 응답 필드에만 있다.
- SQL 로그로 실제 문장을 확인한다(작업 규칙 7절).
  - 잠금 구문은 `for update`와 `for no key update`를 둘 다 찾는다. 이 저장소에서 열차 행 잠금이 `select … from train t1_0 where t1_0.id=? for no key update of t1_0`로 찍힌 기록이 있다(로드맵 239행). `for update`만 찾으면 열차 잠금을 놓칠 수 있다.
  - 전이별로 업무 SQL의 잠금 대상이 `train`인지 `hold`인지 확인한다. 대상 전이는 선점 생성, 취소, 만료, 결제 시작, 결과 반영이다. 어느 전이에서도 `train`을 잠그는 문장(`from train … for update` 또는 `for no key update`)이 없어야 한다.
  - 선점 행 잠금은 유지되어야 한다. 실제로 출력된 SQL 한 줄(`from hold … for …`)을 그대로 보고에 근거로 남긴다.
  - `available_seats`를 읽거나 쓰는 문장이 없다.
- `:bootTestRun`으로 띄워 Flyway가 V5를 적용하고(로그의 `Migrating schema "public" to version "5 - drop train available seats"`), 시드가 들어가며, `GET /trains/1`이 `{"trainId":1,"availableSeats":1000}`, 선점 생성 뒤 998, 취소 뒤 1000을 준다. A1·F1 선점의 `amount`가 119,600(59,800 × 2)이고, `GET /trains/1/seats`의 좌석마다 가격이 시드 단가 59,800이다.
- 로드맵 13-5가 `[x]`이고 기록이 있다.

## 7. 검증 명령

- 중간 점검: `./gradlew :test --rerun --tests "*AvailableSeatsTest*"`(작업 트리에 V5만 더한 상태)
- 빌드와 전체 테스트: `./gradlew build`
- 테스트 수: `./gradlew build` 직후, 아래 SQL 로그 명령보다 먼저 `build/test-results/test/*.xml`에서 클래스 수, `tests` 합, `failures`, `errors`, `skipped`를 집계한다. 선별 테스트를 `--rerun`으로 돌리면 이 폴더의 결과가 덮어쓰이기 때문이다.
- 남은 사용처: `rg -n 'available_seats|availableSeats|decrementIfAvailable|findByIdForUpdate' src`. 기본 `git grep`은 추적하지 않는 파일을 건너뛰므로, 스테이징 전의 V5도 보이도록 `rg`로 찾는다. V1과 V5가 모두 나와야 한다.
- `payment/` 무변경: `git diff --exit-code d5c2448 -- src/main/kotlin/com/example/trainreservation/payment`
- SQL 로그: `SPRING_APPLICATION_JSON='{"logging.level.org.hibernate.SQL":"debug","logging.level.org.springframework.jdbc.core":"debug","logging.level.org.springframework.orm.jpa":"debug"}' ./gradlew :test --rerun --tests "*HoldCreationTest*" --tests "*HoldReleaseTest*" --tests "*PaymentTest*" -i`. 출력에서 `for update`와 `for no key update`를 함께 찾고(예: `grep -nE 'for (no key )?update'`), 각 줄의 대상 테이블을 본다. 테스트 수 집계보다 뒤에 실행한다.
- 실행 확인: `./gradlew :bootTestRun --args='--server.port=0'`로 띄운 뒤 로그의 포트로 아래를 부른다. 끝나면 앱을 끄고 `docker ps`로 Testcontainers 컨테이너가 정리됐는지 본다.
  - `curl -s localhost:<port>/trains/1` → `{"trainId":1,"availableSeats":1000}`
  - `curl -s -X POST localhost:<port>/trains/1/holds -H 'X-User-Id: u1' -H 'Idempotency-Key: k1' -H 'Content-Type: application/json' -d '{"seats":["A1","F1"]}'` → `201`, `amount` 119,600. 이어서 `/trains/1` → 998
  - `curl -s -X POST localhost:<port>/holds/<id>/cancel -H 'X-User-Id: u1'` → `200`, 이어서 `/trains/1` → 1000
  - `curl -s localhost:<port>/trains/1/seats` → 좌석마다 가격 59,800

## 8. 작업 순서

작업 규칙 3절을 따른다.

1. 이 문서 승인(테스트 목록은 "새 테스트 없음, 기존 583개 그대로")
2. `V5`만 더해 중간 점검(6절, 커밋하지 않음)
3. `Train.kt`, `TrainFixture.kt`를 고치고 `SeatStock.kt`의 주석 둘을 정리한다
4. `./gradlew build`로 전체를 돌리고, 바로 테스트 수를 집계한다
5. 남은 사용처 검사(`rg`), `payment/` 무변경(`d5c2448` 기준), SQL 로그, `:bootTestRun`을 확인한다
6. 로드맵을 고치고 보고한다

## 9. 멈추고 보고할 조건

- 중간 점검이 스키마 검증 실패가 아닌 이유로 실패하거나 통과할 때
- `Train.kt`, `TrainFixture.kt` 밖의 코드가 컬럼이나 지울 함수를 쓰고 있을 때
- 기존 테스트가 기대값을 고치지 않으면 통과하지 않을 때
- 테스트 수가 6절과 다를 때
- `payment/`, `web/`, `perf/`나 명세·ADR을 고쳐야 할 때
- 명세나 계획과 다른 판단이 필요할 때

## 10. 커밋 단위

- 커밋은 하나다. V5, `Train.kt`, `TrainFixture.kt`, `SeatStock.kt` 주석, 로드맵, 이 작업 지시를 담는다. V5와 엔티티·도우미를 나눠 커밋하지 않는다(1절). 13-4c, 13-6과 커밋을 나눈다.
- 커밋 메시지에 도구 표시를 넣지 않는다(작업 규칙 4절).

## 11. 보고 항목 (작업 규칙 8절)

1. 바꾼 파일과 요약
2. 명세 번호와 테스트의 대응: 새 테스트 없음. 그대로 통과한 기존 테스트와 대응 절(3절)
3. 실행한 명령과 결과: 중간 점검의 실패 메시지, 두 모듈의 빌드, 루트 `:test`의 수, 남은 사용처 검사, SQL 로그의 해당 줄, `:bootTestRun`의 호출 결과
4. 추측했거나 임의로 정한 것(4절과 구현 중 정한 것)
5. 명세나 ADR의 변경 제안
6. 읽기 안내: `V5__drop_train_available_seats.sql` → `Train.kt` → `TrainFixture.kt`. 이번 변경에서 처음 나온 Kotlin 문법과 Spring 기능
