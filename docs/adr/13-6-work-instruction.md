# 13-6 작업 지시 · 등급별 가격

- 상태: 승인
- 날짜: 2026-12-10
- 기준: ADR 0013(결정 8 등급과 고정 단가, 결정 9 금액 저장 위치, 결정 10 측정 DB와 백필), 13단계 계획 7판 4절 "좌석 등급과 가격"(136~146행)·"뒤 단계에서 더하는 컬럼"(188행)·4절 사례 표의 금액 줄(345행)·6절의 13-6 줄(405행)·검토 반영 10(681행), 로드맵 13단계의 13-6 줄
- 대조: 2026-12-10, `951e61c` 시점의 저장소를 읽어 대조했다. 테스트 수는 13-5 완료 때의 `./gradlew build` 결과다(루트 `:test` 22개 클래스, 583개, 실패·오류·건너뜀 0) `[확인]`.

## 목적

좌석 등급마다 고정 단가를 둔다. 두 시드 열차(경부선, 호남선) 모두 일반석 30,000원, 특등석 50,000원이다(명세 13절).

- 좌석 조회의 `price`는 그 좌석 등급의 단가다. A1은 50,000원, F1은 30,000원이다.
- 새 선점의 `hold.amount`는 요청한 좌석의 등급별 단가 합이다. A1과 F1을 함께 잡으면 80,000원이고, PG에 요청한 결제 금액도 80,000원이다.
- 결제 코드는 바꾸지 않는다. 결제는 지금처럼 `hold.amount`를 읽는다(13-3).
- 13-5의 `:bootTestRun`에서 관측한 119,600원(59,800 × 2)은 이전 단가의 회귀 검증값이다. 13-6 뒤에는 같은 요청이 80,000원이다.

## 이 단계에서 맞출 명세의 절

작업 규칙 1절의 과도기 규칙에 따라 "코드를 명세에 맞춘다"는 아래에만 적용한다. 13-6이 과도기의 마지막 단계다(계획 6절, 검토 반영 11).

- 1절 용어: "열차"(13행, 등급별 단가를 가진다), "등급별 단가"(25행), "결제 금액"(26행)
- 2절 좌석 조회(42행)의 가격, 3절 "열차는 좌석, 등급별 단가와 함께 초기 데이터로 넣는다"(56행)
- 6절 I10(148행). 검증 수단은 공용 검사다.
- 8절 쓰기 트랜잭션 2번(205행): 금액(요청한 좌석의 등급별 단가 합)을 저장할 때 기록한다.
- 12절 "좌석 구성, 반환, 금액" 표의 금액 줄(403행)
- 13절 등급별 단가(467행): 일반석 30,000원, 특등석 50,000원
- 16절 좌석 조회 응답의 가격(523행)

이미 맞는 것(바꾸지 않음):

- 9절 1번(232행): 결제 금액은 선점에 저장된 금액을 읽어 정한다. `PaymentTransactions.begin`이 `hold.amount`를 읽는다 `[확인]`.

## 1. 지금 코드와 대조

### 단가와 금액이 지금 어디서 나오는가 `[확인]`

- **스키마**: `train.unit_price bigint not null check (unit_price >= 0)`(`V1__init.sql:4`, 13-5 뒤 열은 `id`, `total_seats`, `unit_price`). 단가 열은 하나다.
- **엔티티** `train/Train.kt`: `Train(totalSeats, unitPrice)`. 생성자 호출은 `support/TrainFixture.kt:15` 한 곳이다.
- **선점 금액** `hold/SeatHoldCreator.kt`
  - 읽기 단계 문장 1(`EXISTING_AND_TRAIN`, 81행의 `t.unit_price`)이 `t.unit_price`를 읽고, `HoldCreationSnapshot.unitPrice`(nullable, null이면 열차 없음)에 담는다.
  - 문장 2(`SEATS`)가 요청 좌석의 `id`와 `grade`를 읽어 `SeatRow(id, grade)`에 담는다. 등급은 읽지만 쓰지 않는다. 주석이 "등급은 13-6의 금액 계산에서 쓴다"고 예고한다(46행).
  - 조정 메서드가 `amount = unitPrice * seats.size`로 계산해 쓰기 트랜잭션에 넘긴다(32행). 주석 "13-6 전까지는 열차 단가 × 좌석 수다"(31행).
  - 쓰기 트랜잭션(`HoldCreationWrites.create`)은 받은 `amount`를 `Hold`에 저장할 뿐이다. 바꾸지 않는다.
- **좌석 조회 가격** `hold/SeatStock.kt`의 `HoldSeatStock.seats`: 한 문장에서 `t.unit_price`를 읽어 모든 좌석의 `price`로 쓴다. 주석 "13-6에서 등급별 단가로 바꾸는 곳은 이 문장이다"(50행).
- **응답** `web/ResponseMapping.kt`: `SeatBody.price`는 `SeatView.price`를 그대로 옮긴다. `HoldBody.amount`는 `hold.amount`다. 바꿀 것이 없다.
- **결제** `payment/PaymentTransactions.begin`: 결제 시도의 금액을 `hold.amount`에서 읽는다. `git diff --stat 472fc2d HEAD -- src/main/kotlin/com/example/trainreservation/payment`가 비어 있다(13-3 뒤 무변경).
- **공용 검사** `support/InvariantCheck.kt`: I1 (가)~(마), I2, I4, I6, I8, I9가 있고 I10은 없다.
- **좌석 등급** `train/Seat.kt`: `enum class SeatGrade { STANDARD, FIRST }`. I11은 `V3__seat.sql`의 CHECK가 강제한다.

### 시드와 테스트 도우미, 호출부 `[확인]`

- **시드** `src/test/.../LocalSeedData.kt` 30~31행: 경부선 `unitPrice = 59_800`, 호남선 `unitPrice = 52_900`. 17행 주석 "등급별 단가는 13-6에서 넣는다. 그때까지 단가 열은 하나다."
- **도우미** `support/TrainFixture.kt` 14행: `saveTrainWithSeats(trains, jdbc, seatNumbers, unitPrice)`.
- **호출부** 16개 파일 19곳. 경부선 시드와 `SeatLayoutTest`는 59,800, 호남선 시드는 52,900, 나머지는 모두 50,000을 넘긴다.
- **13-6 뒤 사실과 달라지는 테스트 주석** `[확인: rg -n '13-6|등급별|단가' src]`. 위 주석 말고 아래 셋이 더 있다. 기대값은 바꾸지 않고 주석만 지금 상태에 맞춘다(판정: 승인, 2026-12-10).
  - `hold/HoldCreationTest.kt:67` "단가 50,000원 × 2석. 등급별 계산은 13-6이다." → 특등 A1·A2의 금액 100,000원(특등 50,000원 × 2석)을 설명한다
  - `payment/PaymentTest.kt:31` "단가 50,000원, 선점 2석이다." → 기존 사례의 열차 구성(특등 A1~A10, 선점 A1·A2)과 혼합 등급 G1의 열차 구성(특등 A1, 일반 F1)을 설명한다
  - `hold/SeatInsertLockWaitTest.kt:147` "금액은 1석의 단가다." → 특등 A1 한 석의 단가임을 설명한다. 148행의 `train.firstClassUnitPrice` 변경은 테스트 입력 수정이다

| 파일(`src/test/.../`) | 행 | 호출 수 | 지금 단가 | 좌석 |
|---|---|---|---|---|
| `LocalSeedData.kt` | 30, 31 | 2 | 59,800 / 52,900 | 1,000석 |
| `hold/ConcurrentHoldTest.kt` | 194, 197 | 2 | 50,000 | 앞 100석·10석(모두 특등) |
| `hold/HoldCreationTest.kt` | 207 | 1 | 50,000 | 사례마다 다름(A, F 섞임) |
| `hold/HoldReleaseTest.kt` | 141 | 1 | 50,000 | A1~A10 |
| `hold/SeatInsertLockWaitTest.kt` | 187 | 1 | 50,000 | A1~A10 |
| `payment/ConcurrentPaymentTest.kt` | 200 | 1 | 50,000 | 앞 100석 |
| `payment/CoroutinePaymentConnectionTest.kt` | 83 | 1 | 50,000 | A1~A10 |
| `payment/HttpPaymentConnectionTest.kt` | 76 | 1 | 50,000 | A1~A10 |
| `payment/MyReservationsTest.kt` | 61 | 1 | 50,000 | A1~A10 |
| `payment/PaymentTest.kt` | 203 | 1 | 50,000 | A1~A10 |
| `payment/RecoveryTest.kt` | 236 | 1 | 50,000 | A1~A10 |
| `payment/RestartRecoveryTest.kt` | 44~49 | 1 | 50,000 | A1~A10 |
| `train/SeatLayoutTest.kt` | 41 | 1 | 59,800 | 1,000석 |
| `web/AvailableSeatsTest.kt` | 48 | 1 | 50,000 | A1~A10 |
| `web/MissingHeaderTest.kt` | 51, 78 | 2 | 50,000 | A1~A10 |
| `web/SeatAndHoldQueryTest.kt` | 182 | 1 | 50,000 | A1~A4, A10, F1~F5 |

`ALL_SEAT_NUMBERS`는 A1~A50, B1~B50, … 순서다. 그래서 `take(10)`과 `take(100)`은 모두 특등석(A, B호차)이다 `[확인]`.

### 금액을 단언하는 곳과 13-6 뒤의 값

| 위치 | 좌석 | 지금 기대값 | 13-6 뒤 계산(일반 30,000 / 특등 50,000) | 기대값 변경 |
|---|---|---|---|---|
| `payment/PaymentTest.kt:92` `attempt.amount` | A1, A2(특등 둘) | 100,000 | 50,000 × 2 = 100,000 | 없음 |
| `hold/HoldCreationTest.kt:68` `hold.amount` | A1, A2(특등 둘) | 100,000 | 100,000 | 없음 |
| `web/ResponseMappingTest.kt:50` | 엔티티를 직접 만든다(DB 없음) | 100,000 | 단가와 무관 | 없음 |
| `web/SeatAndHoldQueryTest.kt` `seatsJson`(Q1, Q2) | A1~A4, A10, F1~F5 | 모두 50,000 | A호차 50,000, F호차 30,000 | **있음**(4절 2) |
| `web/SeatAndHoldQueryTest.kt` `holdJson`(Q5, Q6) | A1, F1 | 100,000(단가 × 2) | 50,000 + 30,000 = 80,000 | **있음**(4절 2) |
| `web/SeatAndHoldQueryTest.kt` Q4 | A1, F1 | 생성 응답 본문과 비교 | 같음 | 없음 |

- 기존 `PaymentTest`의 100,000은 테스트 열차의 단가(특등 50,000)와 좌석 구성(특등 A1·A2)으로 충족한다. 기대값을 고치지 않는다(계획 검토 반영 10).
- 결제 계약 테스트(`PaymentGatewayContractTest`, `HttpPaymentGateway*Test`)의 100,000은 PG 호출에 직접 넘기는 값이라 단가와 무관하다.

### 테스트 입력이 단가에 기대는 곳

- `hold/SeatInsertLockWaitTest.kt:148`: 테스트가 직접 넣는 선점(A1 한 석)의 금액을 `train.unitPrice`로 넣는다. 13-6 뒤 `unitPrice`는 일반석 단가라서, 특등 A1에 이 값을 넣으면 I10이 깨진다. A1의 등급 단가(`train.firstClassUnitPrice`)로 바꾼다. 입력의 변경이고 기대값은 바꾸지 않는다.
- `RecoveryTest.kt:146`은 `payment_attempt.amount`를 바꾼다(12절 "같은 PG 멱등 키에 다른 내용"). I10은 `hold.amount`만 보므로 영향이 없다.

## 2. 설계

### 마이그레이션 V6

새 파일 `src/main/resources/db/migration/V6__train_first_class_unit_price.sql`:

```sql
-- 13-6(ADR 0013 결정 8): 열차에 등급마다 단가를 하나씩 둔다. 일반 단가는 기존 unit_price, 특등 단가는 이 열이다.
-- 기본값을 두지 않는다. 단가 없이 들어오는 열차를 DB가 막는다. 옮길 값이 없으므로 백필하지 않는다(결정 10).
alter table train add column first_class_unit_price bigint not null check (first_class_unit_price >= 0);
```

- 일반 단가는 기존 `train.unit_price`를 그대로 쓴다(계획 4절 139행). 열 이름을 바꾸지 않는다.
- 기본값 없는 `not null`은 V4(`hold.amount`)와 같은 방식이다. 행이 있는 DB에는 적용되지 않는다. 결정 10에 따라 측정 DB `perf`에는 적용하지 않고, 좌석 버전 관측은 13-8의 새 DB에서 한다. Testcontainers와 `:bootTestRun`은 빈 DB에서 시작한다 `[확인: 13-5의 :bootTestRun에서 V1~V5를 새로 적용]`.

### 등급별 단가

- `train/Train.kt`: `Train(totalSeats, unitPrice, firstClassUnitPrice)`. `unitPrice`는 일반석 단가다. 주석으로 밝힌다(4절 1).
- `train/Seat.kt`에 등급별 단가 값 하나를 더한다.

```kotlin
// 명세 1절 등급별 단가. 열차마다 등급별로 하나씩이고 바뀌지 않는다.
class GradeUnitPrices(val standard: Long, val firstClass: Long) {
	fun of(grade: SeatGrade): Long = when (grade) {
		SeatGrade.STANDARD -> standard
		SeatGrade.FIRST -> firstClass
	}
}
```

- `when`에 `else`를 두지 않는다(작업 규칙 7절). 등급이 늘면 컴파일에서 드러난다.
- 선점 금액과 좌석 조회 가격이 같은 함수를 쓴다. 등급에서 단가를 고르는 규칙이 한 곳에만 있게 하려는 것이다.

### 선점 금액(명세 8절 쓰기 트랜잭션 2번)

- 읽기 단계 문장 1에 `t.first_class_unit_price`를 더한다. `HoldCreationSnapshot.unitPrice: Long?`을 `unitPrices: GradeUnitPrices?`로 바꾼다. null이면 열차가 없다(판정 3, 지금과 같다).
- 조정 메서드의 금액: `amount = snapshot.seats.sumOf { unitPrices.of(it.grade) }`.
  - `snapshot.seats`는 판정 4를 통과한 좌석, 곧 요청한 좌석 전부다(형식 검증에서 중복을 걸렀고 행 수가 같다). 전부 아니면 전무이므로 요청한 좌석과 확보한 좌석은 같다(결정 9).
  - 단가는 바뀌지 않으므로 락 없이 읽은 값을 쓴다(명세 2절, 지금과 같다).
- 쓰기 트랜잭션, 기존 선점 판정(재전송), `Hold.amount`(`updatable = false`)는 바꾸지 않는다. 재전송은 저장된 `hold.amount`를 그대로 돌려준다.
- 주석 두 곳(31행 "13-6 전까지는 …", 46행 "등급은 13-6의 금액 계산에서 쓴다")을 지금 상태에 맞춘다.

### 좌석 조회 가격(명세 2절, 16절)

- `HoldSeatStock.seats`의 한 문장에 `t.first_class_unit_price`를 더한다. 문장 수, 잠금 없음, 순서는 그대로다.
- 행 매핑에서 `GradeUnitPrices(row.getLong("unit_price"), row.getLong("first_class_unit_price")).of(grade)`를 `SeatView.price`로 쓴다.
- 등급별 선택을 SQL의 `case`가 아니라 Kotlin `when`에서 한다. 위 "등급별 단가"와 같은 규칙을 쓰기 위해서다.
- 50행 주석을 지금 상태에 맞춘다.

### 시드와 테스트 도우미

- `saveTrainWithSeats(trains, jdbc, seatNumbers, unitPrice, firstClassUnitPrice)`. 두 단가 모두 기본값을 두지 않는다. 사례마다 단가가 테스트에 드러나고, 기대값을 그 값에서 계산할 수 있게 한다. 계획 181행의 "기본 구성을 두지 않는다"는 좌석 목록에 관한 문장이므로, 단가 인자의 명시는 이 작업의 설계 선택이다(4절 3).
- 호출부 19곳은 `unitPrice = 30_000, firstClassUnitPrice = 50_000`으로 바꾼다. 시드 둘도 같은 값이다(명세 13절, 계획 405행 "시드 열차는 모두 30,000 / 50,000").
  - 지금 특등석만 쓰는 테스트는 특등 단가 50,000이 그대로라서 금액이 바뀌지 않는다.
- `LocalSeedData.kt` 17행 주석을 지금 상태에 맞춘다.

### 공용 검사 I10

`InvariantCheck`에 I10을 더한다.

```sql
-- 명세 6절 I10. 상태와 무관하다. 반환 뒤에도 좌석 연결이 남으므로(I1 (다)) 활성 여부로 거르지 않는다.
select 'hold ' || h.id from hold h
join train t on t.id = h.train_id
where h.amount <> (
    select coalesce(sum(case s.grade when 'FIRST' then t.first_class_unit_price
                                     when 'STANDARD' then t.unit_price end), 0)
    from hold_seat hs join seat s on s.id = hs.seat_id
    where hs.hold_id = h.id
)
```

- I10은 저장된 금액(`hold.amount`)과 그 선점에 연결된 모든 좌석(활성 여부 무관)의 등급별 단가 합을 대조한다.
- 등급 값의 유효성은 V3의 CHECK가 보장한다(I11). I10은 알 수 없는 등급을 잡는 검사가 아니다. `case`의 null은 `sum`이 건너뛰므로 나머지 합이 `hold.amount`와 같으면 위반으로 나오지 않는다. `else`를 두지 않는 것은 두 등급 밖의 값에 단가를 지어내지 않기 위해서다.
- "단가가 바뀌지 않는다는 전제"(명세 I10)는 지금 단가를 바꾸는 코드가 없어 성립한다 `[확인: train을 갱신하는 문장이 main에 없음]`.
- 공용 검사는 DB의 선점 전부를 본다. 그래서 테스트가 직접 넣는 선점도 금액이 맞아야 한다(1절 `SeatInsertLockWaitTest.kt:148`).

## 3. 테스트 목록

### 새 테스트

| 번호 | 대응 | 위치 | 상황 | 기대값(명세 13절의 값에서 계산) |
|---|---|---|---|---|
| G1 | 12절 "좌석 구성, 반환, 금액" 표의 금액 줄(403행), 6절 I10 | `payment/PaymentTest.kt`(새 메서드 하나) | 일반 30,000·특등 50,000 열차(좌석 A1, F1)에서 A1과 F1을 한 선점으로 잡고 결제를 시작해 승인까지 간다 | `hold.amount` 80,000. 결제 시도의 `amount` 80,000. 가짜 PG에 저장된 결제 금액(`mock_pg.payment.amount`) 80,000. 예약 확정. 끝에 공용 검사(I10 포함) |

- 이름: `` `12절 혼합 등급의 금액 - 특등 A1과 일반 F1을 한 선점으로 잡고 결제하면 선점 금액과 PG 결제 금액이 80,000원이다` ``
- 작업 규칙 6절 "순서로 재현할 것"의 "혼합 등급의 금액"이다. 한 규칙을 한 계층에서 한 번 본다.
- "PG에 보낸 결제 금액"은 가짜 PG가 받은 금액을 저장한 `mock_pg.payment`를 PG 멱등 키로 읽어 확인한다. `RecoveryTest.kt:157`이 같은 방식으로 읽는다. 시도의 금액만 보면 PG에 실제로 그 값이 갔는지 알 수 없다.

### 기대값을 바꾸는 기존 테스트(4절 2, 판정: 동의)

`web/SeatAndHoldQueryTest.kt`의 기대 본문 두 함수만 바꾼다. 13-4c 작업 지시가 "13-4c의 가격은 그 열차의 `train.unit_price`이고 … 13-6에서 특등 50,000원·일반 30,000원으로 바뀐다"고 미리 적은 곳이다. 네 테스트는 본문 전체를 STRICT로 비교하므로, 목적이 가격이 아니어도 `price`와 `amount`가 기대 본문에 들어 있다.

- **Q1·Q2 → `seatsJson`**: A호차 좌석(A1~A4, A10)은 50,000원, F호차 좌석(F1~F5)은 30,000원으로 단언한다. 좌석 순서, 등급, 선점·취소에 따른 `AVAILABLE`·`UNAVAILABLE`, 응답 필드의 STRICT 비교는 그대로 둔다.
- **Q5·Q6 → `holdJson`**: A1·F1의 `amount` 기대값을 80,000원으로 바꾼다. 취소 뒤 `CANCELLED`, 만료 뒤 `EXPIRED`인 선점 모두 원래 좌석 `["A1", "F1"]`과 저장된 금액 80,000원을 준다. 상태, 좌석, `expiresAt`의 기대값은 그대로 둔다.
- 열차 생성(182행)을 `unitPrice = 30_000, firstClassUnitPrice = 50_000`으로 바꾸고, 상수 `UNIT_PRICE`를 두 등급의 단가 상수(일반 30,000, 특등 50,000)로 바꾼다.
- 주석 두 곳("13-6 전에는 …")을 지금 상태에 맞춘다.
- 이 두 함수 밖의 기대값은 바꾸지 않는다. Q3, Q4, Q7, Q8, Q9는 그대로다.

기대값을 만드는 방법:

- 기대값은 명세 13절의 수치(일반 30,000, 특등 50,000)와 1절의 등급 규칙(A~E 특등, F~T 일반)으로 테스트 안에 둔다. 구현을 실행해 얻은 값을 옮기지 않는다.
- 운영 코드의 `GradeUnitPrices.of`를 호출해 기대값을 만들지 않는다. 같은 함수로 기대값과 실제값을 만들면 그 함수가 틀려도 테스트가 통과한다.
- Q1·Q2가 좌석 조회의 등급별 가격을 직접 검증한다. 별도 가격 테스트로 나누지 않는다.

### 입력만 바꾸는 기존 테스트

- 호출부 19곳의 단가 인자(1절 표). 기대값은 그대로다.
- `hold/SeatInsertLockWaitTest.kt:148`: 직접 넣는 선점의 금액을 A1의 특등 단가(`train.firstClassUnitPrice`)로. 기대값은 그대로다.
- 테스트 주석 세 곳(`HoldCreationTest.kt:67`, `PaymentTest.kt:31`, `SeatInsertLockWaitTest.kt:147`, 1절). 기대값은 그대로다.

### 그대로 통과해야 하는 기존 테스트

- `PaymentTest.kt:92`의 100,000, `HoldCreationTest.kt:68`의 100,000(특등 A1·A2)
- `SeatLayoutTest`(12절 시드 좌석 구성), `AvailableSeatsTest`, 잔여 수 단언 35곳
- 결제·복구 테스트 전부, 결제 계약 테스트
- 모든 통합·동시성 테스트 끝의 공용 검사. 13-6부터 I10이 함께 돈다.

### 테스트 수

| 구분 | 클래스 | 테스트 |
|---|---|---|
| 13-5(`951e61c`) | 22 | 583 |
| 추가(G1) | 0 | 1 |
| 삭제 | 0 | 0 |
| 13-6 뒤 | 22 | 584 |

## 4. 추측했거나 임의로 정한 것과 판정할 것

1. **일반 단가의 이름** (판정: (가), 2026-12-10): 기존 `train.unit_price`와 Kotlin `unitPrice`를 일반석 단가로 쓰고, V6에서 `first_class_unit_price`를 더한다. 계획 4절 139행("일반 단가는 기존 `train.unit_price`")의 설계와 같다. 열 이름을 바꾸는 마이그레이션을 만들지 않고, `Train`과 `GradeUnitPrices`의 주석으로 일반석 단가임을 밝힌다.
2. **`SeatAndHoldQueryTest` 기대값 변경** (판정: 동의, 2026-12-10)
   - 범위는 `seatsJson`(Q1·Q2: A호차 50,000, F호차 30,000)과 `holdJson`(Q5·Q6: A1·F1 `amount` 80,000) 두 함수다. 세부는 3절.
   - 기대값은 명세의 수치로 두고 운영 코드의 `GradeUnitPrices.of`로 만들지 않는다.
   - Q1·Q2가 좌석 조회의 등급별 가격을 직접 검증하므로 별도 가격 테스트는 두지 않는다.
   - G1은 선점에서 PG까지 전달된 80,000원을 본다. 기존 A1·A2 결제 테스트(`PaymentTest.kt:92`)와 `HoldCreationTest.kt:68`의 기대값은 100,000원으로 유지한다.
3. **도우미의 단가 인자** (판정: (가), 2026-12-10): `saveTrainWithSeats`는 두 단가를 기본값 없는 인자로 받는다. 기존 호출 19곳에 `unitPrice = 30_000, firstClassUnitPrice = 50_000`을 명시한다. 계획 181행의 "기본 구성을 두지 않는다"는 좌석 목록에 관한 문장이므로, 단가 인자의 명시는 이 작업의 설계 선택으로 기록한다.
4. **`GradeUnitPrices`의 위치**: `train/Seat.kt`(등급 enum 옆). 새 파일을 만들지 않는다.
5. **G1의 위치와 PG 금액 확인 방법**: `PaymentTest`에 메서드 하나를 더하고, `mock_pg.payment`를 PG 멱등 키로 읽는다. G1은 전용 열차(좌석 A1, F1 두 개)를 만든다. `PaymentTest`의 `newTrain()`(A1~A10)에는 일반석이 없어서다.
6. **V6의 번호와 이름**: `V6__train_first_class_unit_price.sql`.
7. **`PaymentTransactions.kt:59` 주석**: 13-6 완료 기준("결제 쪽 코드는 13-3 뒤로 바뀌지 않았다")과 충돌하므로 13-6에서도 고치지 않는다. 13-5 로드맵 기록에 있다. 고칠 단계는 따로 판정한다.
8. **`perf/`**: 고치지 않는다(13-8). `perf/reset.sql:7`의 `train` 삽입 열 목록은 `(id, total_seats, available_seats, unit_price)`다. 목록에 `available_seats`가 있고 `first_class_unit_price`가 없다 `[확인: 정적 대조]`. 그래서 새 스키마(V5 이후, V6 이후)에서 이 삽입은 실패할 것으로 예상한다 `[예상: 실행하지 않음]`. 이번 단계에서 측정 DB에 접속하지 않는다. 13-5 기록의 `available_seats` 문장과 함께 13-8에서 고친다.

## 5. 허용 범위와 금지 범위

허용:

- 새 파일 `src/main/resources/db/migration/V6__train_first_class_unit_price.sql`
- `train/Train.kt`: `firstClassUnitPrice` 필드와 `unitPrice`의 주석
- `train/Seat.kt`: `GradeUnitPrices`
- `hold/SeatHoldCreator.kt`: 읽기 단계 문장 1의 열, `HoldCreationSnapshot`의 단가, 조정 메서드의 금액 계산, 주석 두 곳. 쓰기 트랜잭션(`HoldCreationWrites`)과 기존 선점 판정은 바꾸지 않는다.
- `hold/SeatStock.kt`: `HoldSeatStock.seats`의 문장과 행 매핑의 가격, 50행 주석. `release`, `available`은 바꾸지 않는다.
- `support/TrainFixture.kt`: 시그니처와 생성자 호출
- `support/InvariantCheck.kt`: I10 질의와 `assertAll`의 한 줄
- `LocalSeedData.kt`: 두 열차의 단가, 17행 주석
- 호출부 19곳의 단가 인자(1절 표). `SeatInsertLockWaitTest.kt:148`의 입력과 147행 주석
- `payment/PaymentTest.kt`: G1 메서드 하나와 그 테스트가 쓰는 열차 생성, 31행 클래스 주석. 기존 메서드와 기대값은 바꾸지 않는다.
- `hold/HoldCreationTest.kt:67`의 주석. 68행의 기대값은 바꾸지 않는다.
- `web/SeatAndHoldQueryTest.kt`의 열차 생성, 단가 상수, `seatsJson`, `holdJson`, 주석 두 곳(4절 2). 테스트 메서드 본문과 다른 기대값은 바꾸지 않는다.
- 로드맵 13-6의 `[x]`와 기록, 이 작업 지시의 상태

금지:

- `src/main/kotlin/.../payment/` 전부(주석 포함). 완료 기준이 13-3 뒤 무변경이다.
- `web/`의 운영 코드(`ResponseMapping.kt`, `Controllers.kt`). 응답 필드와 응답 코드는 바뀌지 않는다.
- `hold/`의 위 두 파일 밖, `HoldCreationWrites`, `Hold.kt`, `mock-pg/`
- `V1`~`V5` 마이그레이션의 수정, `application.yaml`
- 금액의 재계산 경로(재전송, 취소, 단건 조회, 결제에서 다시 더하기). 금액은 새 선점을 저장할 때 한 번만 계산한다.
- 단가를 바꾸는 코드, 단가를 비율로 계산하는 코드(ADR 0013 검토한 대안)
- G1 밖의 새 테스트, `PaymentTest`·`HoldCreationTest`·`ResponseMappingTest`의 금액 기대값 변경, 4절 2 밖의 기대값 변경, 기대값을 운영 코드(`GradeUnitPrices.of` 등)로 계산하는 것
- `perf/`, 실험 문서, 계획 문서, 명세, ADR의 수정
- 의존성 추가와 버전 변경
- `git push`, 원격 추가, 브랜치, tag, 이미 만든 커밋의 수정
- 측정 DB(`perf-pg`의 `perf`)에 연결하거나 마이그레이션을 적용하는 것, Docker 볼륨과 측정용 컨테이너를 만들거나 지우는 것

금지 범위의 것을 고쳐야 한다고 판단되면 고치지 말고 멈추고 보고한다.

## 6. 완료 기준

- **구현 전 실패 확인**(작업 규칙 3절). 순서는 둘이다.
  1. 준비: V6, `Train.firstClassUnitPrice`, `GradeUnitPrices`, 도우미 시그니처와 호출부 19곳, `SeatInsertLockWaitTest.kt:148`, I10, G1, `SeatAndHoldQueryTest`의 `seatsJson`·`holdJson`을 먼저 바꾼다. 금액 계산과 좌석 조회 가격은 아직 지금 코드(`unit_price` × 좌석 수, 모든 좌석에 `unit_price`)다.
  2. `./gradlew :test --rerun`을 실행해 아래가 의도한 이유로 실패하는 것을 확인하고 실패 모양을 보고에 적는다.
     - G1: `hold.amount` 기대 80,000, 실제 60,000(30,000 × 2)
     - `PaymentTest.kt:92`, `HoldCreationTest.kt:68`: 기대 100,000, 실제 60,000. 기대값을 고치지 않은 기존 테스트가 단가 구조 때문에 깨지는 것을 본다.
     - Q1, Q2: A호차 `price` 기대 50,000, 실제 30,000. Q5, Q6: `amount` 기대 80,000, 실제 60,000.
     - 공용 검사 I10 위반(`I10: hold …`)이 선점을 만드는 테스트의 끝에서 보고된다. 공용 검사는 `@AfterEach`에서 돌므로 특등석으로 선점을 만드는 통합·동시성 테스트 대부분이 이 이유로 함께 실패한다. 준비 단계의 I10 실패는 의도한 결과다.
     - 보고에는 실패한 테스트를 (a) 본문 단언만, (b) `@AfterEach`의 I10만, (c) 둘 다로 나눠 적는다. (c)는 중복으로 표시하고, (a)+(b)+(c)가 Gradle이 보고한 실패 테스트 수와 맞는지 확인한다.
  3. 다른 이유(컴파일 오류, 스키마 오류 등)로 실패하면 고친 뒤 다시 확인한다. 위 실패가 나타나지 않으면 멈추고 보고한다.
- `./gradlew build`가 두 모듈에서 성공한다.
- 루트 `:test`는 22개 클래스, 584개, 실패·오류·건너뜀 각 0이다. `./gradlew build` 직후, 선별 테스트로 결과 XML을 덮어쓰기 전에 집계한다. 수가 다르면 차이를 설명하기 전에는 완료로 보지 않는다.
- `git diff --exit-code 472fc2d -- src/main/kotlin/com/example/trainreservation/payment`가 0으로 끝난다(13-3 뒤 무변경).
- `PaymentTest.kt:92`, `HoldCreationTest.kt:68`, `ResponseMappingTest`의 100,000이 바뀌지 않았다. `git diff 951e61c -- src/test`에서 기대값이 바뀐 곳은 4절 2의 두 함수(`seatsJson`, `holdJson`)뿐이고, 테스트 코드가 `GradeUnitPrices`를 참조하지 않는다.
- 남은 사용처 검사: `rg -n 'unit_price|unitPrice|first_class_unit_price|firstClassUnitPrice' src`의 결과가 이 문서의 허용 범위 안에만 있다.
  - 예상 결과에 포함되는 선언: 기존 마이그레이션 `V1__init.sql`의 `unit_price` 선언, 새 `V6`의 `first_class_unit_price` 선언, `Train.kt`의 두 필드
  - 운영 코드에서 업무상 단가를 읽는 경로는 선점 생성(`SeatHoldCreator`의 읽기 단계 문장 1)과 좌석 조회(`HoldSeatStock.seats`) 두 곳뿐이다.
- SQL 로그로 실제 문장을 확인한다(작업 규칙 7절).
  - 선점 생성의 읽기 단계 문장 1이 `t.unit_price`, `t.first_class_unit_price`를 읽고, 쓰기 트랜잭션의 `insert into hold`가 계산한 금액을 넣는다. `train`을 잠그는 문장(`for update`, `for no key update`)이 없다.
  - 좌석 조회는 한 문장이고 `train`을 잠그지 않는다.
  - 결제 시작이 금액을 위해 `seat`나 `train`을 읽지 않는다.
- `:bootTestRun`으로 띄워 아래를 확인한다. 이 환경에서 `curl`이 거부되면 13-5처럼 Git Bash 스크립트를 드려 소유자가 실행한다.
  - Flyway가 `6 - train first class unit price`를 적용한다.
  - 경부선(`/trains/1/seats`)과 호남선(`/trains/2/seats`) 모두 좌석 1,000개, 가격 50,000이 250개(A~E호차), 30,000이 750개(F~T호차)다. A1은 50,000, F1은 30,000이다.
  - 경부선 A1·F1 선점이 `201`, `amount` 80,000이다. 같은 요청 키의 재전송도 80,000이다.
  - 그 선점의 결제 시작이 확정으로 끝난다. PG에 간 금액 80,000은 G1이 확인한다(로컬 실행은 가짜 PG라 `mock_pg.payment`를 HTTP로 볼 수 없다).
- 로드맵 13-6이 `[x]`이고 기록이 있다.

## 7. 검증 명령

- 구현 전 실패 확인: `./gradlew :test --rerun`(6절의 준비 상태)
- 빌드와 전체 테스트: `./gradlew build`
- 테스트 수: `./gradlew build` 직후, 아래 선별 명령보다 먼저 `build/test-results/test/*.xml`에서 클래스 수, `tests` 합, `failures`, `errors`, `skipped`를 집계한다.
- 새 테스트와 기대값이 바뀐 테스트: `./gradlew :test --rerun --tests "*PaymentTest*" --tests "*SeatAndHoldQueryTest*" --tests "*HoldCreationTest*"`
- 결제 코드 무변경: `git diff --exit-code 472fc2d -- src/main/kotlin/com/example/trainreservation/payment`
- 테스트 기대값 변경 범위: `git diff 951e61c -- src/test`. 테스트가 운영 코드로 기대값을 만들지 않는지: `rg -n GradeUnitPrices src/test`(결과 없음)
- 남은 사용처: `rg -n 'unit_price|unitPrice|first_class_unit_price|firstClassUnitPrice' src`
- SQL 로그: `SPRING_APPLICATION_JSON='{"logging.level.org.hibernate.SQL":"debug","logging.level.org.springframework.jdbc.core":"debug","logging.level.org.springframework.orm.jpa":"debug"}' ./gradlew :test --rerun --tests "*PaymentTest*" --tests "*SeatAndHoldQueryTest*" -i`. 출력에서 `unit_price`와 `for (no key )?update`를 찾고 각 줄의 대상 테이블을 본다. 테스트 수 집계보다 뒤에 실행한다.
- 실행 확인: `./gradlew :bootTestRun --args='--server.port=0'`로 띄운 뒤 로그의 포트로 아래를 부른다. 끝나면 앱을 끄고 `docker ps`로 Testcontainers 컨테이너가 정리됐는지 본다.
  - `GET /trains/1/seats`, `GET /trains/2/seats`: 가격별 좌석 수, A1과 F1의 가격
  - `POST /trains/1/holds`(`X-User-Id: u1`, `Idempotency-Key: <새 키>`, `{"seats":["A1","F1"]}`) → `201`, `amount` 80,000. 같은 키로 한 번 더 → 같은 본문
  - `POST /holds/<id>/payments`(`X-User-Id: u1`, `Idempotency-Key: <새 키>`) → 확정

## 8. 작업 순서

작업 규칙 3절을 따른다.

1. 이 문서 승인(테스트 목록, 4절의 판정)
2. 6절의 준비 단계를 적용하고 `./gradlew :test --rerun`으로 구현 전 실패를 확인한다
3. 구현한다: `SeatHoldCreator`의 읽기 문장과 금액 계산, `HoldSeatStock.seats`의 가격, 시드 단가
4. 대상 테스트를 실행한다
5. `./gradlew build`로 전체를 돌리고 바로 테스트 수를 집계한다
6. 결제 코드 무변경, 기대값 변경 범위, 남은 사용처, SQL 로그, `:bootTestRun`을 확인한다
7. 로드맵을 고치고 보고한다

## 9. 멈추고 보고할 조건

- 구현 전 실패가 6절의 모양과 다를 때
- `payment/`나 `web/`의 운영 코드를 바꿔야 할 때
- `PaymentTest`, `HoldCreationTest`, `ResponseMappingTest`의 금액 기대값을 바꿔야 통과할 때
- 기존 선점(재전송)의 금액이 다시 계산되는 경로가 필요해 보일 때
- 등급별 계산을 구현한 뒤에도 서비스가 만든 선점에서 I10이 위반될 때. 준비 단계(6절)의 I10 실패는 의도한 결과라서 이 조건이 아니다.
- 테스트 수가 6절과 다를 때
- 명세나 계획과 다른 판단이 필요할 때

## 10. 커밋 단위

- 커밋은 하나다. V6, 운영 코드, 공용 검사, 시드, 도우미와 호출부, G1, `SeatAndHoldQueryTest`의 두 기대값 함수, 로드맵, 이 작업 지시를 담는다. 13-5, 13-7과 커밋을 나눈다.
- 커밋 메시지에 도구 표시를 넣지 않는다(작업 규칙 4절).

## 11. 보고 항목 (작업 규칙 8절)

1. 바꾼 파일과 요약
2. 명세 번호와 테스트의 대응: G1, 기대값을 바꾼 Q1·Q2·Q5·Q6, 그대로 통과한 100,000 테스트 둘
3. 실행한 명령과 결과: 구현 전 실패 모양, 두 모듈의 빌드, 루트 `:test`의 수, 결제 코드 무변경, 남은 사용처, SQL 로그의 해당 줄, `:bootTestRun`의 호출 결과
4. 추측했거나 임의로 정한 것(4절과 구현 중 정한 것)
5. 명세나 ADR의 변경 제안
6. 읽기 안내: `V6` → `Seat.kt`의 `GradeUnitPrices` → `SeatHoldCreator`의 금액 → `HoldSeatStock.seats` → `InvariantCheck`의 I10 → `PaymentTest`의 G1. 이번 변경에서 처음 나온 Kotlin 문법과 Spring 기능
