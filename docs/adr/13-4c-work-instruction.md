# 13-4c 작업 지시 · 조회

- 상태: 승인
- 날짜: 2026-12-09
- 기준: ADR 0013(결정 6 좌석 조회 API, 결정 15 예매 조회), 13단계 계획 7판 4절의 API 표와 그 아래 목록·6절의 13-4c 줄, 로드맵 13단계의 13-4c 줄
- 대조: 2026-12-09, `9354a8b` 시점의 저장소를 읽어 대조했다. 테스트 수는 13-4b 완료 때의 `./gradlew build` 결과다(루트 `:test` 21개 클래스, 571개, 실패·오류·건너뜀 0) `[확인]`.

## 목적

명세 2절과 16절의 새 조회 둘을 만든다.

- 좌석 조회 `GET /trains/{id}/seats`: `X-User-Id` 없이 좌석마다 번호, 등급, 가격, `AVAILABLE` 또는 `UNAVAILABLE`을 준다.
- 선점 단건 조회 `GET /holds/{id}`: `X-User-Id`가 필요하다. 소유자에게 선점 생성의 성공 응답과 같은 항목을 준다. 취소·만료 뒤에도 원래 좌석과 저장된 금액을 준다.

둘 다 읽기 전용이다. 좌석 확보, 반환, 결제는 바꾸지 않는다.

## 이 단계에서 맞출 명세의 절

작업 규칙 1절의 과도기 규칙에 따라 "코드를 명세에 맞춘다"는 아래에만 적용한다.

- 2절의 좌석 조회, 선점 단건 조회
- 4절 "허용하지 않는 것"의 "소유자가 아닌 사용자의 … 단건 조회는 거절한다"
- 12절 "조회" 표 다섯 줄(취소 행 수정, 만료 행 추가 뒤)과 그 아래 한 줄
- 16절의 헤더(`X-User-Id`가 필요 없는 요청에 좌석 조회), 경로 두 줄, 응답 본문의 단건 조회·좌석 조회 문장, 응답 코드(200 조회, 404 `TRAIN_NOT_FOUND`·`HOLD_NOT_FOUND`)

맞추지 않는 것(뒤 단계):

- 좌석 조회의 가격을 등급별 단가로: 13-6. 13-4c의 가격은 그 열차의 `train.unit_price`이고, 특등·일반이 같은 값이다. 13-6에서 특등 50,000원·일반 30,000원으로 바뀐다(명세 13절).
- `available_seats` 컬럼과 `Train` 필드의 삭제: 13-5
- 확정 전 선점의 목록 조회: 범위 밖(계획 3절, 결정 15)

## 1. 지금 코드와 대조

### 있는 것과 재사용 범위

- **`HoldBody`** (`web/ResponseMapping.kt:24`): `holdId, trainId, seats, amount, status, expiresAt`. 명세 16절의 선점 생성 성공 응답과 항목이 같다 `[확인]`.
  - 단건 조회의 응답 본문으로 **그대로 쓴다**. 새 본문 클래스를 만들지 않는다. "선점 생성의 성공 응답과 같은 항목"을 같은 클래스로 보장하기 위해서다.
  - 본문을 만드는 `holdBody(hold, seats)`(`ResponseMapping.kt:76`, private)도 그대로 쓴다. 좌석은 호차 → 번호의 숫자 오름차순이다. 생성·재전송·취소와 같다.
  - `amount`는 `hold.amount`(선점에 저장된 값)를 읽는다. 다시 계산하지 않는다 `[확인]`.
- **`HoldSeatNumbers.of(holdId)`** (`hold/SeatNumbers.kt:31-40`): 그 선점의 좌석 번호를 활성·비활성 구분 없이 읽는다. 반환 뒤에도 연결이 남으므로(I1 (다)) 취소·만료된 선점의 원래 좌석을 준다 `[확인]`. `@Transactional`이 없어 호출자의 트랜잭션을 쓴다.
  - 단건 조회의 좌석으로 **그대로 쓴다**. 취소 응답(`HoldService.cancel`)과 생성의 재전송 판정(`HoldTransactions.findExisting`)이 이미 같은 함수를 쓴다.
- **헤더 검사 `withHeaders`** (`web/Controllers.kt:47`): 사용자 ID가 없거나 비었으면 `400 MISSING_USER_ID`, 100자를 넘으면 `400 INVALID_HEADER`. 단건 조회에 `needsRequestKey = false`로 그대로 쓴다. 취소(`HoldController`)와 내 예약 조회가 같은 방식이다.
- **404 사유 코드** `HOLD_NOT_FOUND`(`ResponseMapping.kt:73`): 취소·결제 시작이 "대상 없음"과 "소유자 아님"을 같은 코드로 준다. 단건 조회도 같게 한다.
- **`trainNotFoundResponse()`** (`ResponseMapping.kt:71`): 잔여 좌석 조회가 쓴다. 좌석 조회의 없는 열차에 그대로 쓴다.
- **`SeatStock`** (`hold/SeatStock.kt`): 반환과 잔여 수의 인터페이스. 구현 `HoldSeatStock`은 좌석 연결로 계산하고 열차 행을 잠그지 않는다. 좌석 조회를 이 인터페이스에 더한다(아래).

### 없는 것

- `GET /trains/{id}/seats`, `GET /holds/{id}` 경로가 없다 `[확인]`.
- 선점을 잠그지 않고 읽어 소유자를 확인하는 서비스 함수가 없다. 취소는 `findByIdForUpdate`로 잠근다(`HoldService.kt:67`). 단건 조회는 잠그지 않는다.
- 좌석마다 상태를 주는 조회가 없다. `SeatStock.available`은 수만 센다.

### 바꾸지 않는 것

- `GET /trains/{id}`(`TrainController.availableSeats`, `TrainBody(trainId, availableSeats)`)의 응답. `AvailableSeatsTest`의 STRICT 비교가 그대로 통과해야 한다.
- `GET /reservations`(`ReservationController`, `payment/ReservationQueryService`, `ReservationView(reservationId, holdId)`)의 응답과 코드. `payment/`는 건드리지 않는다.

## 2. 설계

### 선점 단건 조회

- 위치: `hold/HoldService.kt`에 `find(userId, holdId): HoldLookup`을 더한다. `payment/` 밖이다.
- `@Transactional(readOnly = true)`. 선점과 그 좌석 번호를 한 트랜잭션에서 읽는다.
  - `holds.findById(holdId)`로 읽는다. 잠그지 않는다(`FOR UPDATE` 없음). 단건 조회는 상태를 바꾸지 않으므로 잠글 이유가 없다.
  - 없으면 `HoldLookup.Rejected(HOLD_NOT_FOUND)`, 소유자가 아니면 `HoldLookup.Rejected(NOT_OWNER)`다. 소유자 확인은 좌석을 읽기 전에 한다. 남의 선점의 좌석을 읽지 않는다.
  - 소유자면 `HoldLookup.Found(hold, seatNumbers.of(holdId))`다.
- 새 sealed 타입 `HoldLookup { Found(hold, seats) ; Rejected(reason) }`와 `enum class LookupRejection { HOLD_NOT_FOUND, NOT_OWNER }`를 `HoldService.kt`의 `HoldCancellation` 옆에 둔다. 거절 사유를 둘로 나눠 두는 이유: 서비스 결과에서는 구분하고 응답에서만 합친다. 취소(`CancelRejection`)와 결제(`PaymentRejection`)와 같은 방식이다.
- 응답: `ResponseMapping.kt`에 `holdLookupResponse(result: HoldLookup)`을 더한다.
  - `Found` → `200`, `holdBody(hold, seats)`
  - `Rejected(HOLD_NOT_FOUND)`, `Rejected(NOT_OWNER)` → `404 {"code": "HOLD_NOT_FOUND"}`. 두 경우의 응답이 같다. 남의 선점이 있다는 것을 드러내지 않는다(명세 16절).
- 경로: `HoldController`에 `@GetMapping("/holds/{id}")`. `withHeaders(userId, null, needsRequestKey = false)`.

### 좌석 조회

- 위치: `SeatStock`에 `seats(trainId: Long): List<SeatView>?`를 더하고 `HoldSeatStock`에 구현한다. `null`이면 열차가 없다(`available`과 같은 약속).
  - 새 값 `SeatView(number: SeatNumber, grade: SeatGrade, price: Long, available: Boolean)`. `hold/SeatStock.kt`에 둔다.
- 한 문장으로 읽는다. 상태와 가격이 한 스냅샷에서 나온다.

  ```sql
  select s.car, s.no, s.grade, t.unit_price,
         exists(select 1 from hold_seat hs where hs.seat_id = s.id and hs.active) as taken
  from train t
  left join seat s on s.train_id = t.id
  where t.id = :trainId
  order by s.car, s.no
  ```

  - 열차가 없으면 행이 0개 → `null`. 열차가 있으면 좌석 행마다 하나다. 좌석이 없는 열차는 공용 검사 I1 (가)가 허용하지 않지만, 왼쪽 조인이라 좌석 열이 null인 행 하나가 나오면 빈 목록으로 본다.
  - `taken`은 활성 좌석 연결이 있는지다. 명세 16절 "활성 좌석 연결이 있는 좌석이 `UNAVAILABLE`"을 그대로 옮긴다. 선점 상태(`ACTIVE`, `PAYING`, `CONFIRMED`)를 보지 않는다. 점유자와 결제 진행 상태는 읽지도 않는다.
  - 가격은 `t.unit_price`다(13-6 전). 13-6에서 등급별 단가로 바꾸는 곳은 이 문장 하나다.
  - `order by s.car, s.no`: `no`가 정수라 숫자 순이다(A2가 A10보다 앞). `car`는 `varchar(1)`이고 A~T 대문자뿐이다. collation 영향은 13-1에서 확인했다(계획 4절) `[확인]`.
  - 열차 행을 잠그지 않는다. `available_seats`를 읽지 않는다.
- 응답: `ResponseMapping.kt`에 `seatsResponse(trainId, seats: List<SeatView>?)`를 더한다.
  - `null` → `trainNotFoundResponse()`(`404 TRAIN_NOT_FOUND`)
  - 아니면 `200`, 본문 `SeatsBody(trainId, seats: List<SeatBody>)`, `SeatBody(seat: String, grade: SeatGrade, price: Long, status: SeatAvailability)`
  - `enum class SeatAvailability { AVAILABLE, UNAVAILABLE }`
  - 예: `{"trainId": 7, "seats": [{"seat": "A1", "grade": "FIRST", "price": 50000, "status": "UNAVAILABLE"}, …]}`
- 경로: `TrainController`에 `@GetMapping("/trains/{id}/seats")`. 헤더를 받지 않는다. `GET /trains/{id}`와 같다.

## 3. 테스트 목록

### 공통 조건

- 위치: 새 클래스 `web/SeatAndHoldQueryTest`. `AvailableSeatsTest`와 같은 설정이다(`@SpringBootTest`, `@AutoConfigureMockMvc`, `@Import(TestcontainersConfiguration, TestClockConfiguration, InvariantCheck)`, `@AfterEach`의 공용 검사).
- HTTP 경로(MockMvc)로 확인한다. 이 단계에서 새로 생기는 것이 컨트롤러·응답 대응·조회 쿼리를 잇는 경로라서다. 선점 생성과 취소도 HTTP로 부른다.
- 테스트 열차는 10석(A1~A4, A10, F1~F5), 단가 50,000이다. 특등과 일반이 함께 있어야 등급이 응답에 실리는 것을 볼 수 있다. A10을 넣어 A2가 A10보다 앞서는지(숫자 순)를 같은 STRICT 비교에서 본다. 이 단계에서 `price`는 두 등급 모두 그 열차의 현재 단가다.
- 사용자 ID는 `"user-" + UUID`, 요청 키도 새로 만든다.
- 본문 비교는 `JsonCompareMode.STRICT`다. 점유자·결제 상태 같은 필드가 응답에 끼면 실패한다.

### 목록

| # | 테스트 | 명세 | 기대 |
|---|---|---|---|
| Q1 | 좌석 A1을 선점한 뒤 `X-User-Id` 없이 좌석 조회를 하면 A1만 `UNAVAILABLE`이다 | 12절 조회 1행, 2절, 16절 응답 본문 | `200`. 좌석 10개가 A1, A2, A3, A4, A10, F1~F5 순서다(A2가 A10보다 앞). A1은 `UNAVAILABLE`, 나머지 9개는 `AVAILABLE`이다. 등급은 A가 `FIRST`, F가 `STANDARD`, 가격은 모두 50,000이다. 본문은 `trainId`와 `seats`뿐이고 좌석 항목은 `seat, grade, price, status`뿐이다 |
| Q2 | 그 선점을 취소한 뒤 좌석 조회를 하면 A1이 다시 `AVAILABLE`이다 | 12절 조회 2행 | 취소 `200` 뒤 좌석 조회 `200`. 10개 모두 `AVAILABLE`이다 |
| Q3 | 없는 열차의 좌석 조회는 `404 TRAIN_NOT_FOUND`다 | 16절 응답 코드(404 대상 없음) | `404`, 본문 `{"code": "TRAIN_NOT_FOUND"}` |
| Q4 | 선점의 주인이 단건 조회를 하면 선점 생성의 성공 응답과 같은 항목을 준다 | 12절 조회 3행, 16절 응답 본문 | `200`. 본문이 생성 응답 본문과 STRICT로 같다(`holdId, trainId, seats, amount, status=ACTIVE, expiresAt`) |
| Q5 | 주인이 취소된 선점의 단건 조회를 하면 원래 좌석과 저장된 금액을 주며 상태는 `CANCELLED`다 | 12절 조회 4행 | `200`. `seats`가 생성 때의 `["A1", "F1"]`, `amount`가 생성 응답의 값(100,000), `status`가 `CANCELLED`다 |
| Q6 | 주인이 만료된 선점의 단건 조회를 하면 원래 좌석과 저장된 금액을 주며 상태는 `EXPIRED`다 | 12절 조회 5행(이 단계에서 추가), 2절, 16절 응답 본문 | 시계를 만료 시각으로 옮기고 `ExpirationJob.run()`을 직접 부른 뒤 `200`. `seats`, `amount`가 생성 때와 같고 `status`가 `EXPIRED`다 |
| Q7 | 다른 사용자의 선점 단건 조회는 `404 HOLD_NOT_FOUND`다 | 4절 허용하지 않는 것(단건 조회), 12절 조회 아래 줄, 16절 응답 본문 | `404`, 본문이 정확히 `{"code": "HOLD_NOT_FOUND"}`다(STRICT) |
| Q8 | 없는 선점의 단건 조회는 `404 HOLD_NOT_FOUND`다 | 16절 응답 코드(404 대상 없음) | `404`, 본문 `{"code": "HOLD_NOT_FOUND"}` |
| Q9 | `X-User-Id`가 없는 선점 단건 조회는 `400 MISSING_USER_ID`다 | 16절 헤더(필수), 응답 코드(400 헤더 누락) | `400`, 본문 `{"code": "MISSING_USER_ID"}` |

`web/ResponseMappingTest`의 응답 코드 표에 세 줄을 더한다(같은 `cases()` 안의 `Case`):

| # | 사례 | 기대 |
|---|---|---|
| M1 | 단건 조회 | `200`, `seats`가 호차 → 번호 순(`["A2", "A10"]`), `amount` 100,000 |
| M2 | 단건 조회 선점 없음 | `404 HOLD_NOT_FOUND` |
| M3 | 단건 조회 소유자 아님 | `404 HOLD_NOT_FOUND` |

- Q7과 Q8은 각각 `404`와 정확한 본문 `{"code": "HOLD_NOT_FOUND"}`를 기대한다. 서로의 실행 결과에 기대지 않는다. 두 기대가 같으므로 남의 선점과 없는 선점이 응답으로 구분되지 않는다.
- Q7과 M3, Q8과 M2는 한 규칙을 두 계층에서 보는 것처럼 보인다. 나눈 기준은 기존과 같다. `ResponseMappingTest`는 16절 응답 코드 표를 서버 없이 옮긴 것을 보고(취소·결제의 "소유자 아님"과 같은 줄), Q7·Q8은 서비스의 소유자 확인부터 응답까지의 경로를 HTTP로 본다. 서비스 계층 테스트는 따로 두지 않는다.
- 소유자가 아닌 요청이 좌석 번호 조회까지 가지 않는다는 것은 테스트로 단언하지 않고 SQL 로그로 확인한다(6절).
- 좌석 조회에는 `ResponseMappingTest` 줄을 더하지 않는다. 성공·`404`가 Q1·Q3에서 경로째 확인된다.
- 헤더 누락은 Q9 하나만 둔다. 공백 값과 100자 초과는 `withHeaders`를 공유하므로 입력 조합을 늘리지 않는다(작업 규칙 6절 "만들지 않는 테스트").
- 좌석 조회에 헤더를 줘도 무시되는지는 따로 시험하지 않는다. 받지 않는 헤더의 조합이라 명세에 대응할 상황이 없다.

### 저장된 금액에 대한 한계

Q4~Q6은 단건 조회가 생성 때와 같은 금액을 돌려주는지를 확인한다. 13-4c에서는 `hold.amount`와 `단가 × 좌석 수`가 늘 같아서(단가는 바뀌지 않는다), 이 테스트만으로는 단건 조회가 저장값을 읽는지 다시 계산하는지 가리지 못한다.

이 단계에서 단건 조회가 저장값을 읽는 경로는 아래 둘로 확인한다.

- 코드: 응답은 `holdBody`가 만들고, `holdBody`는 `hold.amount`를 그대로 쓴다.
- SQL 로그: 단건 조회의 문장은 `hold` 조회와 좌석 번호 조회뿐이다. 가격을 다시 계산하는 데 필요한 `train` 조회(`unit_price`)가 없다.

13-6의 혼합 등급 결제 사례(특등 A1 + 일반 F1 = 80,000)가 검증하는 대상은 선점 금액과 PG 요청 금액이다. 그 사례만으로 단건 조회 경로가 검증된다고 보지 않는다. 테스트에서 단가와 다른 금액을 SQL로 넣는 방법도 쓰지 않는다. 13-6의 금액 조건(I10)이 공용 검사에 들어가면 깨지는 입력이라서다.

### 테스트 수

| 구분 | 클래스 | 테스트 |
|---|---|---|
| 지금(`9354a8b`) | 21 | 571 |
| `SeatAndHoldQueryTest` Q1~Q9 | +1 | +9 |
| `ResponseMappingTest` M1~M3 | 0 | +3 |
| 13-4c 뒤 | 22 | 583 |


## 4. 추측했거나 임의로 정한 것과 판정

1. **명세 12절 "조회" 표(승인됨).** 취소 행의 기대 결과를 "원래 좌석과 선점에 저장된 금액을 주며 상태는 `CANCELLED`다"로 고치고, 바로 아래에 "주인이 만료된 선점의 단건 조회를 한다 → 원래 좌석과 선점에 저장된 금액을 주며 상태는 `EXPIRED`다"를 더한다. Q6은 새 행에 대응한다.
2. **좌석 조회의 응답 모양(승인됨).** 최상위 필드는 `trainId`, `seats`, 좌석별 필드는 `seat`, `grade`, `price`, `status`다. 등급은 `FIRST`, `STANDARD`다. `price`는 두 등급 모두 그 열차의 현재 단가다(13-6 전).
3. **좌석 조회의 순서(승인됨).** 호차 → 좌석 번호의 숫자 오름차순이다. Q1의 열차에 A10을 넣어 A2가 A10보다 앞서는지 본다.
4. **소유자 확인(승인됨).** Q7·Q8에서 HTTP로 본다. 둘은 각각 `404`와 정확한 본문 `{"code": "HOLD_NOT_FOUND"}`를 기대한다. 소유자가 아닌 요청이 좌석 번호 조회로 가지 않는 것은 SQL 로그로 본다.
5. **파일 범위와 재사용(승인됨).** `SeatStock`은 좌석 목록과 점유 여부를 한 문장으로 읽는다. `HoldService.find`는 선점을 잠그지 않고 읽어 소유자를 확인한 뒤 `HoldSeatNumbers.of`를 부른다. 응답은 기존 `HoldBody`와 `holdBody`를 쓴다. `Controllers`, `SeatStock`, `HoldService`, `ResponseMapping`이 바뀌고, 기존 두 조회와 `payment/`는 그대로다.
6. **단건 조회는 선점 행을 잠그지 않는다.** 취소와 결제 중에도 바로 답한다. 한 읽기 트랜잭션에서 선점과 좌석 번호를 읽으므로, 그 사이에 취소가 커밋돼도 READ COMMITTED에서 두 문장이 다른 스냅샷일 수 있다. 상태는 취소 전, 좌석은 같다(좌석 연결은 지우지 않고 활성 여부만 바뀌며 단건 조회는 활성 여부를 보지 않는다). 그래서 응답의 항목끼리 어긋나지 않는다 `[추론]`.
7. **좌석 조회는 한 문장이다.** 좌석 목록과 상태를 따로 읽으면 다른 스냅샷이 섞인다. 1,000석 열차에서 요청마다 1,000행이고 좌석마다 `exists` 부분 조회다. 성능은 13-8의 관측에서 본다(계획 7절 4번). 이 단계에서 측정하지 않는다.

## 5. 허용 범위와 금지 범위

허용:

- `web/Controllers.kt`: `TrainController`에 `GET /trains/{id}/seats`, `HoldController`에 `GET /holds/{id}`
- `web/ResponseMapping.kt`: `SeatsBody`, `SeatBody`, `SeatAvailability`, `seatsResponse`, `holdLookupResponse`. `HoldBody`, `holdBody`는 바꾸지 않고 쓴다.
- `hold/HoldService.kt`: `find`, `HoldLookup`, `LookupRejection`. `create`, `cancel`, `expire`는 바꾸지 않는다.
- `hold/SeatStock.kt`: 인터페이스의 `seats`, `HoldSeatStock.seats`, `SeatView`. `release`, `available`은 바꾸지 않는다.
- 새 파일 `web/SeatAndHoldQueryTest.kt`(Q1~Q9)
- `web/ResponseMappingTest.kt`: `cases()`에 M1~M3. 기존 줄은 바꾸지 않는다.
- 명세 12절 "조회" 표: 취소 행의 기대 결과 수정과 그 바로 아래 만료 행 추가(테스트를 쓰기 전에)
- 로드맵 13-4c의 `[x]`와 기록, 이 작업 지시의 상태

금지:

- `payment/` 전부(`ReservationQueryService`, `ReservationView` 포함), `GET /trains/{id}`와 `GET /reservations`의 응답과 코드
- `hold/SeatHoldCreator.kt`, `hold/Transition.kt`, `hold/TransitionWriter.kt`, `hold/ExpirationJob.kt`, `hold/ExpirationScheduler.kt`, `hold/HoldTransactions.kt`, `hold/SeatNumbers.kt`, `train/`, `mock-pg/`
- 마이그레이션 추가·수정, `application.yaml`
- 등급별 가격(13-6), `available_seats` 삭제(13-5), 선점 목록 조회
- 3절 목록 밖의 테스트 추가, 기존 테스트의 기대값 변경
- 4절 1(12절 두 줄) 외의 명세·ADR 수정, 계획 문서와 실험 문서의 수정
- 의존성 추가와 버전 변경
- `git push`, 브랜치, tag, 이미 만든 커밋의 수정
- Docker 볼륨과 측정용 컨테이너를 손으로 만들거나 지우는 것

금지 범위의 것을 고쳐야 한다고 판단되면 고치지 말고 멈추고 보고한다.

## 6. 완료 기준

- Q1~Q9와 M1~M3가 통과하고, 새 테스트 끝의 공용 검사가 통과한다.
- 테스트를 먼저 쓰고, 구현 전에 의도한 이유로 실패하는 것을 확인했다(작업 규칙 3절). 순서는 둘로 나눈다. 한꺼번에 쓰면 M1~M3의 컴파일 실패가 Q1~Q9의 실행을 막기 때문이다.
  1. 기존 API만으로 준비할 수 있는 Q1~Q9를 먼저 쓰고 실행해 HTTP 실패를 기록한다. 경로가 없으므로 Spring의 "경로 없음" 응답이 온다. Q3·Q7·Q8은 원래 기대 상태도 `404`이므로, 상태 코드가 아니라 도메인 오류 본문(`{"code": …}`)이 일치하지 않아 실패했는지 실패 메시지로 확인한다.
  2. 그다음 M1~M3를 더해 새 타입·함수(`HoldLookup`, `LookupRejection`, `holdLookupResponse`)가 없어 생기는 컴파일 실패를 확인한다.
  실패 모양을 보고에 적는다.
- `./gradlew build`가 두 모듈에서 성공한다.
- 루트 `:test`는 22개 클래스, 583개, 실패·오류·건너뜀 각 0이다. 수가 다르면 차이를 설명하기 전에는 완료로 보지 않는다.
- `AvailableSeatsTest`와 `MyReservationsTest`가 기대값을 고치지 않고 통과한다. `git diff --stat -- src/main/kotlin/com/example/trainreservation/payment`가 비어 있다.
- SQL 로그로 두 조회의 실제 문장을 확인한다(작업 규칙 7절).
  - 단건 조회: `hold`를 잠그지 않는 조회(`for update` 없음)와 좌석 번호 조회 둘이고, 읽기 전용 트랜잭션 하나에서 실행된다. 가격 재계산용 `train` 조회가 없다. 소유자가 아닌 요청(Q7)은 `hold` 조회 뒤 좌석 번호 조회까지 가지 않는다.
  - 좌석 조회: 위 2절의 문장 하나. `train`에 `for update`가 없고 `available_seats`를 읽지 않는다.
- `:bootTestRun`으로 띄워 시드 열차의 좌석 조회가 1,000개(특등 250, 일반 750)를 주고, 선점 생성 → 단건 조회 → 취소 → 단건 조회 → 좌석 조회가 명세대로 응답하는 것을 확인한다.
- 로드맵 13-4c가 `[x]`이고 기록이 있다.

## 7. 검증 명령

- 빌드와 전체 테스트: `./gradlew build`
- 테스트 수: `build/test-results/test/*.xml`에서 클래스 수, `tests` 합, `failures`, `errors`, `skipped`
- 새 테스트만: `./gradlew :test --rerun --tests "*SeatAndHoldQueryTest*" --tests "*ResponseMappingTest*"`
- 바뀌지 않는 응답: `./gradlew :test --rerun --tests "*AvailableSeatsTest*" --tests "*MyReservationsTest*"`
- `payment/` 무변경: `git diff --stat -- src/main/kotlin/com/example/trainreservation/payment`
- SQL 로그: `SPRING_APPLICATION_JSON='{"logging.level.org.hibernate.SQL":"debug","logging.level.org.springframework.jdbc.core":"debug","logging.level.org.springframework.orm.jpa":"debug"}' ./gradlew :test --rerun --tests "*SeatAndHoldQueryTest*" -i`. 환경변수 `LOGGING_LEVEL_ORG_HIBERNATE_SQL`은 소문자 로거 이름(`org.hibernate.sql`)으로 묶여 Hibernate 문장이 찍히지 않으므로(구현 중 확인) 대소문자를 지키는 `SPRING_APPLICATION_JSON`으로 준다.
- 실행 확인: `./gradlew :bootTestRun --args='--server.port=0'`로 띄운 뒤 로그의 포트로 아래를 부른다. 끝나면 앱을 끄고 `docker ps`로 Testcontainers 컨테이너가 정리됐는지 본다.
  - `curl -s localhost:<port>/trains/1/seats` → 좌석 1,000개
  - `curl -s -X POST localhost:<port>/trains/1/holds -H 'X-User-Id: u1' -H 'Idempotency-Key: k1' -H 'Content-Type: application/json' -d '{"seats":["A1","F1"]}'` → `201`
  - `curl -s localhost:<port>/holds/<id> -H 'X-User-Id: u1'` → 생성 응답과 같은 본문
  - `curl -s localhost:<port>/holds/<id> -H 'X-User-Id: u2'` → `404 HOLD_NOT_FOUND`
  - 취소 뒤 단건 조회와 좌석 조회

## 8. 작업 순서

작업 규칙 3절을 따른다.

1. 테스트 목록 승인(이 문서). 명세 12절의 취소 행을 고치고 만료 행을 더한다.
2. Q1~Q9를 쓰고 실행해 HTTP 실패를 기록한다(6절).
3. M1~M3를 더해 컴파일 실패를 확인한다(6절).
4. 구현한다(2절).
5. 새 테스트와 바뀌지 않는 응답의 테스트를 실행한다.
6. `./gradlew build`로 전체를 돌린다.
7. SQL 로그와 `:bootTestRun`을 확인한다.
8. 로드맵을 고치고 보고한다.

## 9. 멈추고 보고할 조건

- `HoldBody`나 `holdBody`를 바꿔야 단건 조회가 생성 응답과 같아질 때
- `GET /trains/{id}`나 `GET /reservations`의 응답, `payment/`의 코드를 바꿔야 할 때
- 좌석 조회를 한 문장으로 쓸 수 없거나 열차 행을 잠가야 할 때
- 기존 테스트가 기대값을 고치지 않으면 통과하지 않을 때
- 테스트 수가 6절과 다를 때
- 명세나 계획과 다른 판단이 필요할 때

## 10. 커밋 단위

- 커밋은 하나다. 구현, 테스트, 명세 12절 두 줄, 로드맵, 이 작업 지시를 담는다. 13-5와 커밋을 나눈다.
- 커밋 메시지에 도구 표시를 넣지 않는다(작업 규칙 4절).

## 11. 보고 항목 (작업 규칙 8절)

1. 바꾼 파일과 요약
2. 명세 번호와 테스트의 대응: Q1~Q9, M1~M3
3. 실행한 명령과 결과: 두 모듈의 빌드, 루트 `:test`의 수, 구현 전 실패 모양, SQL 로그의 해당 줄, `:bootTestRun`의 호출 결과
4. 추측했거나 임의로 정한 것(4절과 구현 중 정한 것)
5. 명세나 ADR의 변경 제안
6. 읽기 안내: `ResponseMapping.kt`의 새 본문 → `HoldService.find`, `HoldSeatStock.seats` → `Controllers.kt`의 두 경로 → `SeatAndHoldQueryTest.kt`. 이번 변경에서 처음 나온 Kotlin 문법과 Spring 기능
