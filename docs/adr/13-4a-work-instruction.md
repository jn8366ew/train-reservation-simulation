# 13-4a 작업 지시 · 좌석 선점 전환

- 상태: 승인
- 날짜: 2026-12-09
- 기준: ADR 0013, 13단계 계획 7판 4절("선점 요청의 판정 순서", "확보와 반환", "밖에서 보이는 것", "불변 조건", "테스트로 고정할 사례")·6절의 13-4a·"바뀌지 않는 파일", 로드맵 13단계의 13-4a 줄, 계획 15절 "13-0을 닫으며 정한 것" 4·10번과 "13-0 후속 판정"
- 대조: 2026-12-09, `472fc2d` 시점의 저장소를 읽어 대조했다. 테스트 수는 13-3 완료 때의 `./gradlew build` 결과다(22개 클래스, 502개, 실패·오류·건너뜀 0) `[확인]`.

## 목적

선점 생성과 반환을 수량 방식에서 좌석 방식으로 바꾼다.

- 요청은 좌석 번호 목록을 받는다. 선점을 저장하고 같은 쓰기 트랜잭션에서 좌석 연결(`hold_seat`)을 넣는다.
- 반환은 그 선점의 좌석 연결만 비활성으로 바꾼다.
- 재전송은 열차와 좌석 집합을 비교한다.
- 성공 응답의 `seats`는 좌석 번호 목록이 되고 `amount`가 더해진다.
- 공용 검사의 I1을 좌석 기준으로 바꾼다.

이 단계에서는 열차 행의 `available_seats`를 읽지도 쓰지도 않는다. 컬럼과 `Train`의 필드는 13-5까지 남지만 갱신되지 않는다.

## 이 단계에서 맞출 명세의 절

작업 규칙 1절의 과도기 규칙에 따라, "코드를 명세에 맞춘다"는 아래에만 적용한다.

- 4절: H1의 조건과 재고 효과. H3, H4, H7의 재고 효과(그 선점의 좌석 연결을 비활성으로)
- 5절: 선점 생성의 요청 식별(열차와 좌석 집합, 순서 무시)
- 6절 I1 (가)~(마)
- 8절:
  - "저장 묶음"의 H1, H3, H4 줄
  - "선점 생성" 전부. 다만 2번 "금액(요청한 좌석의 등급별 단가 합)"의 계산식은 제외하고, 13-3의 `열차 단가 × 좌석 수`를 그대로 쓴다
  - "락을 얻는 순서", "잔여 수"
- 12절: 아래 2절의 테스트 목록에 적은 상황
- 16절:
  - "좌석 목록"
  - "응답 본문"의 선점 생성 성공 응답
  - "응답 코드"의 `INVALID_SEATS`(뜻이 좌석 목록 규칙으로 바뀜)와 `SEAT_TAKEN`

맞추지 않는 것(뒤 단계):

- 2절의 좌석 조회와 선점 단건 조회, 16절의 두 조회 경로와 응답: 13-4c
- 12절 "선점 경합"의 좌석 경합 사례와 락 대기: 13-4b
- 12절 "조회": 13-4c
- I10과 금액 계산식(등급별 단가 합), 좌석 조회의 가격: 13-6
- `available_seats` 컬럼과 `Train` 필드의 삭제: 13-5

## 1. 선점과 재전송

### 요청과 응답

- `web/Controllers.kt`:
  - 27행 `data class HoldRequest(val seats: Int?)` → `HoldRequest(val seats: List<String?>?)`
  - 원소를 `String?`으로 받는 이유가 있다. `List<String>`으로 두면 null 원소가 Kotlin 모듈의 검사 없이 들어와, 정규식 검사에서 500이 될 수 있다 `[추론: Jackson Kotlin 모듈의 기본 설정은 컬렉션 원소의 null을 검사하지 않는다]`.
  - `seats`가 없으면(누락) 지금처럼 컨트롤러가 `INVALID_SEATS`로 거절한다(83행).
  - 배열이 아닌 값(`{"seats": 3}` 같은 것)은 역직렬화에 실패한다. 지금의 `RequestBodyAdvice`(57~61행)가 `INVALID_SEATS`로 바꾼다. 26행과 55~56행의 "수량" 주석은 좌석 목록으로 고친다.
- `web/ResponseMapping.kt`:
  - 22행 `HoldBody(holdId, trainId, seats: Int, status, expiresAt)` → `HoldBody(holdId, trainId, seats: List<String>, amount: Long, status, expiresAt)`
  - `seats`는 좌석 번호 목록이고, 순서는 호차 → 번호 오름차순이다. 명세는 순서를 정하지 않으므로, 같은 선점이 늘 같은 순서로 보이게 정한 것이다(아래 4절 "임의로 정한 것").
  - `amount`는 `hold.amount`다. 좌석 수는 따로 주지 않는다(명세 16절).
  - `when`(31~37행): `NOT_ENOUGH_SEATS` 분기를 `SEAT_TAKEN → 409`로 바꾼다. `else`가 없으므로 사유 값과 함께 바꿔야 컴파일된다.
- DB의 `hold.seats`는 좌석 수 그대로 둔다(결정 17). 쓰는 곳은 I2의 합계, 한도 검사(`sumSeats`), 결제 금액 계산이 없어진 뒤의 기록이다.
- `HoldBody`를 쓰는 곳은 선점 생성의 응답(생성, 재전송)과 취소의 응답(`cancellationResponse`, 50~52행) 둘이다 `[확인]`. 성공한 취소(취소, 재취소)도 같은 `HoldBody`를 쓴다(승인 때 정한 것 2). `seats`는 취소한 선점의 원래 좌석 목록, `amount`는 저장된 `hold.amount`다.
- 좌석 순서: 생성·재전송·취소 응답 모두 호차 → 좌석 번호의 숫자 오름차순이다. 정렬은 `holdBody` 한곳에서 한다.

### 서비스와 결과 형식

- `HoldService.create`(51~57행): `seats: List<String?>`를 받아 형식 검증을 맨 먼저 하고, 통과한 `List<SeatNumber>`를 생성 구현과 `findExisting`에 넘긴다. 고유 제약 위반 뒤에 `transactions.findExisting`을 부르는 구조는 그대로다.
  - 형식 검증을 생성 구현이 아니라 `HoldService`에 둔다. 고유 제약 위반 뒤의 `findExisting`도 검증된 좌석 집합이 필요하기 때문이다. 읽기 단계보다 먼저라는 명세 8절은 그대로 지킨다(구현 중 정함).
- `HoldCreator.create(userId, trainId, seats: Int, requestKey)` → `create(userId, trainId, seats: List<SeatNumber>, requestKey)`. 지금 `seats <= 0` 검사(`ConditionalUpdateHoldCreator.kt:23`)는 지운다.
- `HoldCreation.Created`, `HoldCreation.Existing`, `HoldCancellation.Cancelled`, `HoldCancellation.Unchanged`는 응답에 쓸 좌석 번호 목록을 함께 담는다. 예: `Created(hold, seats: List<SeatNumber>)`.
- `HoldService.cancel`은 전이 뒤 그 선점의 좌석 번호를 읽어 결과에 담는다. 조회는 비활성 연결도 포함한다.
  - `Hold` 엔티티는 좌석 목록을 갖지 않는다. 좌석 연결은 JPA로 매핑하지 않고 SQL로 다룬다. 13-1에서 `SeatRepository`를 두지 않은 것과 같은 방향이다.
  - `ConcurrentHoldTest`처럼 `creation.hold.id`를 읽는 코드는 그대로 쓸 수 있다.
- `HoldRejection`(`HoldService.kt:28~34`): `NOT_ENOUGH_SEATS`를 `SEAT_TAKEN`으로 바꾼다. `INVALID_SEATS`는 이름을 그대로 두고 뜻을 좌석 목록 규칙으로 바꾼다(계획 4절).

### 형식 검증 (판정 1)

새 파일 `hold/SeatNumbers.kt`에 순수 함수 하나를 둔다. 예: `parseSeatNumbers(raw: List<String?>): List<SeatNumber>?`

같은 파일에 선점의 좌석 번호 조회(`HoldSeatNumbers`)를 둔다. 활성·비활성 연결을 모두 읽는다. 취소 응답, `findExisting`, T13이 쓴다.

- 정규형은 `^[A-T]([1-9]|[1-4][0-9]|50)$`다(명세 16절).
- 빈 목록, null 원소, 정규형이 아닌 표기, 같은 좌석의 중복이면 null을 돌려준다. 그러면 생성 구현이 `INVALID_SEATS`로 거절한다.
- `SeatNumber`는 호차(`String`, 한 글자)와 번호(`Int`)를 가진다. 표기는 `"A1"`이다. 정렬은 호차 → 번호다.
- 읽기 단계보다 먼저 한다(명세 8절). DB를 읽지 않는다.

### 판정 순서와 판정 위치

명세 8절의 여섯 단계를 아래 위치에서 판정한다. 앞 단계에서 걸리면 뒤 단계를 보지 않는다.

| 단계 | 거절 | 판정 위치 |
|---|---|---|
| 1. 형식 | `400 INVALID_SEATS` | `HoldService.create`의 첫 줄(DB 전) |
| 2. 요청 키 | 같으면 기존 선점, 다르면 `422 REQUEST_KEY_CONFLICT` | 읽기 단계(문장 1). 쓰기 트랜잭션의 고유 제약 위반 뒤에는 `findExisting` |
| 3. 열차 존재 | `404 TRAIN_NOT_FOUND` | 읽기 단계(문장 1) |
| 4. 좌석 존재 | `400 INVALID_SEATS` | 읽기 단계(문장 2) |
| 5. 1인 한도 | `409 USER_LIMIT_EXCEEDED` | 쓰기 트랜잭션에서만(권고 락 → 저장 → 합계) |
| 6. 점유 | `409 SEAT_TAKEN` | 쓰기 트랜잭션에서만(좌석 연결 삽입의 행 수) |

### 읽기 단계

`ConditionalUpdateReads.read`(58~68행 근처)를 읽기 전용 트랜잭션의 두 문장으로 바꾼다. 행 잠금과 권고 락을 요청하지 않는다. 명세 8절은 읽기 단계를 여러 문장으로 나눠도 된다고 정한다. 한도와 점유를 읽기 단계에서 판정하지 않기 때문이다.

- **문장 1:** 지금의 `READ`(81행부터)에서 출발한다.
  - `t.available_seats`와 `owned_seats` 부분 질의를 뺀다. 한도와 잔여는 읽기 단계에서 보지 않는다.
  - 기존 선점의 좌석 번호를 함께 읽는다. 예: `(select array_agg(s.car || s.no) from hold_seat hs join seat s on s.id = hs.seat_id where hs.hold_id = h.id) as hold_seat_numbers`
  - 선점과 그 좌석 연결은 한 트랜잭션으로 커밋되므로, 한 문장 안에서 선점이 보이면 그 연결도 보인다.
  - `t.id`(열차 존재)와 `t.unit_price`(13-3)는 그대로 읽는다.
- **판정:**
  - 기존 선점이 있으면 `matchExisting`을 부른다(아래).
  - 열차가 없으면 `TRAIN_NOT_FOUND`다.
- **문장 2:** 열차가 있고 기존 선점이 없을 때만 실행한다.
  - 요청한 좌석의 id와 등급을 그 열차에서 찾는다(명세 8절 4번). 예: `select id, grade from seat where train_id = :trainId and car || no in (:numbers)`
  - 찾은 행 수가 요청한 좌석 수와 다르면 `INVALID_SEATS`다. 형식 검증에서 중복을 걸렀으므로 행 수 비교로 충분하다.
  - 좌석 id를 `NamedParameterJdbcTemplate`의 목록 매개변수로 넘긴다. Hibernate의 튜플 바인딩은 쓰지 않는다(계획 4절 `[미확인]`).
  - 등급은 읽어서 스냅샷에 담지만 이 단계에서는 쓰지 않는다. 금액은 13-3과 같은 `열차 단가 × 좌석 수`이고, 등급별 계산은 13-6이다(승인 때 정한 것).
- 문장 1과 문장 2는 다른 스냅샷이다. 그 사이에 같은 요청 키의 선점이 커밋되면, 쓰기 트랜잭션의 저장에서 고유 제약 위반이 나고 `findExisting`이 판정한다. 그래서 재전송이 한도나 점유로 거절되지 않는다(명세 8절의 이유 문장).

### 재전송 판정

- `matchExisting(existing, trainId, seats)`(`HoldTransactions.kt:23~25`)는 지금 열차와 수량을 비교한다. 이것을 열차와 **좌석 집합**의 비교로 바꾼다.
  - 기존 선점의 좌석 번호 집합과 요청한 좌석 번호 집합을 `Set`으로 비교한다. 순서를 무시한다.
  - 같으면 `Existing(existing, 기존 선점의 좌석 번호 목록)`, 다르면 `REQUEST_KEY_CONFLICT`다.
  - 취소·만료된 선점도 좌석 연결이 남아 있으므로(I1 (다)) 같은 방식으로 비교한다(명세 5절).
- `HoldTransactions.findExisting`(15~19행): 고유 제약 위반 뒤에 새 읽기 전용 트랜잭션에서 선점과 그 좌석 번호(`HoldSeatNumbers`)를 읽어 `matchExisting`에 넘긴다.
- 요청 키 판정은 형식 검증 다음이다. 표기가 틀린 좌석이 있으면 기존 선점과 비교하기 전에 `INVALID_SEATS`가 된다. 표기는 맞지만 그 열차에 없는 좌석이면 좌석 존재(4번)보다 먼저 요청 키 판정에서 `REQUEST_KEY_CONFLICT`가 된다(명세 5절).

## 2. 확보, 반환, 불변 조건

### 쓰기 트랜잭션 (확보)

`ConditionalUpdateWrites.create`(119~146행)를 명세 8절의 네 단계로 바꾼다.

1. 권고 락: `holds.lockUserTrain(userId.hashCode(), trainId.toInt())` 그대로
2. 선점 저장: `Hold(seats = 좌석 수, amount = 열차 단가 × 좌석 수, …)`. 금액 계산식은 13-3 그대로다.
3. 한도: `holds.sumSeats(...)`. 방금 저장한 선점이 들어 있다. 넘으면 `rejectAndRollback(USER_LIMIT_EXCEEDED)`
4. 좌석 연결: 계획 4절의 문장을 `NamedParameterJdbcTemplate`으로 실행한다.

   ```sql
   insert into hold_seat (hold_id, seat_id, active)
   select :holdId, s.id, true from seat s
   where s.id in (:seatIds)
   order by s.id
   on conflict (seat_id) where active do nothing
   ```

   들어간 행 수가 요청한 좌석 수와 다르면 `rejectAndRollback(SEAT_TAKEN)`이다.

- **열차 행:** `trains.decrementIfAvailable` 호출(지금 142행)을 지운다. 열차 행을 잠그거나 바꾸지 않는다. `ConditionalUpdateWrites`의 `trains` 의존성도 쓰이지 않게 되면 지운다.
- **저장 순서:** 선점 저장은 IDENTITY라 즉시 INSERT된다. 그래서 같은 트랜잭션의 좌석 연결 INSERT가 외래 키를 만족한다. `NamedParameterJdbcTemplate`은 `JpaTransactionManager`의 트랜잭션에서 같은 연결을 쓴다 `[추론: 13-1과 같은 전제, 롤백으로 확인하지 않았다]`. 이 전제는 아래 "일부만 확보한 경우"의 테스트가 확인한다.

### 요청 좌석의 일부만 확보한 경우

- 4번의 한 문장은 비어 있는 좌석의 연결을 넣고, 이미 활성 연결이 있는 좌석은 건너뛴다. 예: `[A4, A5]`에서 A5가 점유돼 있으면 A4의 행이 들어가고 행 수는 1이다.
- 1 ≠ 2이므로 `rejectAndRollback(SEAT_TAKEN)`이 롤백을 표시한다(`ConditionalUpdateHoldCreator.kt:149~152`). 쓰기 트랜잭션이 가장 바깥이라, 정상 반환 뒤 롤백된다.
- 롤백되는 것은 그 트랜잭션의 쓰기 전부다. 2번에서 저장한 `hold` 행, 4번에서 들어간 A4의 `hold_seat` 행이 모두 해당한다.
- 이 경로는 3절 테스트 T8이 확인한다. 거절 뒤 그 사용자의 새 `hold`가 없고, A4의 `hold_seat` 행이 없고(잔여 수가 아니라 연결 행을 직접 센다), 다른 사용자가 곧바로 A4를 잡을 수 있다.
- 공용 검사의 I1 (다)도 이 경로를 잡는다. 선점은 롤백되고 좌석 연결만 커밋되면 연결의 `hold_id`가 가리키는 선점이 없으므로 외래 키가 먼저 막는다. 선점만 커밋되면 행 수 0 ≠ 좌석 수다.

### 반환

- `hold/SeatStock.kt`의 `TrainRowSeatStock.release`(24~28행)를 아래 한 문장으로 바꾼다. 열차 행을 잠그지 않는다(명세 8절 "기존 선점을 바꾸는 처리는 선점 행을 먼저 잠그고 그다음 그 선점의 좌석 연결을 바꾼다. 열차 행을 잠그지 않는다").

  ```sql
  update hold_seat set active = false where hold_id = :holdId and active
  ```

  - 다른 선점의 좌석을 건드리지 않게 하는 것은 `hold_id = :holdId`다. `and active`는 빈 갱신을 줄일 뿐이다(계획 4절).
  - 이미 비활성이면 0행이 바뀌고 효과가 없다(I7, 구조).
- `available`(30~31행): 열차의 총 좌석 수에서 그 열차의 활성 좌석 연결 수를 뺀다(명세 8절 "잔여 수"). 열차가 없으면 null이다. `available_seats` 열을 읽지 않는다.
- `SeatStock` 인터페이스는 시그니처를 유지한다. `TransitionWriter`(바뀌지 않는 파일)가 `seatStock.release(hold)`를 부르기 때문이다.
- `SeatStock.kt` 6행(판정 때 말한 7행. 13-2에서 import 한 줄이 빠져 당겨졌다)의 인터페이스 주석은 판정대로 "좌석 반환과 잔여 수 조회를 담당한다."로 고친다. 16~17행의 구현 주석도 "좌석 연결로 반환과 잔여 수를 계산한다"는 뜻으로 고친다.
- `TrainRowSeatStock`은 열차 행을 쓰지 않게 되므로 `HoldSeatStock`으로 이름을 바꾼다(승인 때 정한 것 1).

### 반환된 선점의 이력과 새 주인

명세 12절 "갑이 A1을 선점했다가 취소하고, 을이 A1을 선점한 뒤, 갑의 선점에 좌석 반환을 다시 실행한다"를 아래와 연결한다.

- **테스트 T13** (`HoldReleaseTest`): 갑 `[A1]` 생성 → 갑 취소 → 을 `[A1]` 생성 → `seatStock.release(갑의 선점)`을 직접 부른다.
  - 직접 부르는 이유: 취소된 선점을 다시 취소하면 전이 판단이 `NoChange`를 돌려주고 `HoldService.cancel`이 `TransitionWriter`를 부르지 않아 반환에 닿지 않는다(계획 4절 `[확인]`).
  - 기대 1: 을의 A1 연결이 활성이다.
  - 기대 2: 갑의 선점의 좌석 번호는 `[A1]`이다. 연결 행이 남아 있고 비활성이다. 좌석 번호는 응답에 쓰는 것과 같은 조회 함수로 읽는다.
  - 기대 3: 잔여 수가 총 좌석 − 1이다.
  - 기대 1과 2는 `hold_seat` 행의 존재와 `active`를 직접 읽어 확인한다. 잔여 수가 우연히 맞아도 잘못된 반환을 잡기 위해서다.
  - 기대 4: 마지막에 갑이 원래 요청 키로 `[A1]`을 재전송하면 갑의 기존 `CANCELLED` 선점이 `Existing`으로 돌아오고(좌석 `[A1]`), 을의 A1 연결은 계속 활성이다. 취소 이력이 보존되고 재전송이 그 이력을 실제로 읽는 경로를 함께 본다.
- **새 I1 검사**와의 대응:
  - (다) 행 수 = 좌석 수: 갑의 선점은 `CANCELLED`라도 연결 1행이 남아야 한다. 반환이 행을 지우면 잡힌다.
  - (라) 활성 여부와 상태: 다시 한 반환이 을의 A1까지 비활성으로 만들면, 을의 선점은 `ACTIVE`인데 연결이 비활성이라 잡힌다.
  - (나) 좌석당 활성 연결 최대 하나: 반환이 갑의 연결을 다시 활성으로 만들면 A1에 활성 둘이 되어 잡힌다. DB의 부분 고유 인덱스도 막는다.

### 공용 검사 `support/InvariantCheck.kt`

- 지금의 I1(열차 행 `available_seats` 식, 41~51행)을 지운다. 이 단계부터 `available_seats`를 줄이지 않으므로 옛 식은 깨진다(계획 4절).
- 명세 6절 I1 (가)~(마)의 검사 다섯을 더한다. 각각 위반한 행을 돌려주는 질의다.
  - (가) 열차마다 `seat` 행 수 = `train.total_seats`
  - (나) `hold_seat`에서 `active`인 행이 `seat_id`마다 최대 하나
  - (다) 모든 선점에서 `hold_seat` 행 수 = `hold.seats`
  - (라) `hold_seat.active` = (선점 상태가 `ACTIVE`, `PAYING`, `CONFIRMED`)
  - (마) `hold_seat`의 좌석의 `train_id` = 선점의 `train_id`
- I2, I4, I6, I8, I9와 `checkI8`은 그대로다. I10은 13-6이다.
- 공용 검사는 DB의 열차 전부를 본다. 그래서 (가) 때문에, **테스트가 만드는 모든 열차는 총 좌석 수만큼 좌석 행을 가져야 한다**. 아래 3절의 "입력을 바꾸는 테스트"가 이 때문이다.

## 3. 테스트

### 테스트 목록 (승인 대상)

기대값은 명세에서 계산했다. 1인 한도는 4(명세 13절), 테스트 열차의 단가는 50,000이다. "한 자리만 더 잡을 수 있는 사용자"는 같은 열차에 3석을 가진 사용자다.

**`hold/HoldCreationTest` (순서를 정해 호출)**

- **T1** `H1 선점 생성`: 10석 열차(A1~A10)에 `[A1, A2]`
  - `Created`, 응답 좌석 `[A1, A2]`, `hold.seats` 2, `amount` 100,000
  - 활성 연결 2, 잔여 8, 만료 시각은 시계 + 5분
- **T2** `16절 좌석 목록, 8절 판정 1 형식`: 하나의 표 입력 테스트로, 경우 여섯이다. `[]`, `[A1, A1]`, `[a1]`, `[A01]`, `[A1, A99]`(12절 거절 사유 표의 1행), `[null]`(문자열이 아닌 원소의 대표값, 로드맵)
  - 모두 `INVALID_SEATS`
  - 선점과 연결이 생기지 않고 잔여 10
- **T3** `12절 거절 사유(없는 열차)`: 기존 테스트를 옮긴다. `TRAIN_NOT_FOUND`, 선점 없음
- **T4** `12절 거절 사유 4. 좌석 존재, 한도와 없는 좌석`: 좌석 A1~A3, F1만 있는 4석 열차. 사용자가 `[A1, A2, A3]`를 가진 뒤 `[F1, F2]`
  - `INVALID_SEATS`
  - 새 선점과 연결이 없고 F1이 비어 있다(좌석 존재를 한도보다 먼저 본다)
- **T5** `12절 거절 사유 5. 한도와 점유가 겹침`: 10석 열차. 사용자가 `[A1, A2, A3]`, 다른 사용자가 `[A5]`를 가진 뒤 사용자가 `[A4, A5]`
  - `USER_LIMIT_EXCEEDED`
  - 사용자의 선점은 1건, A4에 연결이 없다
- **T6** `12절 거절 사유 5. 한도(둘 다 빔)`: 사용자가 `[A1, A2, A3]`를 가진 뒤 `[A4, A6]`
  - `USER_LIMIT_EXCEEDED`
  - 사용자의 선점은 1건, 잔여 7
- **T7** `12절 거절 사유 6. 점유`: 사용자가 `[A1, A2, A3]`, 다른 사용자가 `[A4]`를 가진 뒤 사용자가 `[A4]`
  - `SEAT_TAKEN`
  - 사용자의 선점은 1건
- **T8** `H1 조건 불충족, 8절 전부 아니면 전무, 12절 부분 점유 없음`: 다른 사용자가 `[A5]`를 가진 뒤 새 사용자가 `[A4, A5]`
  - `SEAT_TAKEN`
  - 새 사용자의 선점이 없고, A4의 `hold_seat` 행이 없고, A5의 연결은 다른 사용자의 것 하나만 활성이다(행을 직접 읽는다)
  - 세 번째 사용자가 곧바로 `[A4]`를 잡을 수 있다(`Created`)
- **T9** `12절 요청 식별 - 재전송, 좌석의 순서만 다름`: `[A1, A2]` 뒤 같은 키로 `[A2, A1]`
  - `Existing`, 같은 선점 id, 선점 1건, 연결 2, 잔여 8
- **T10** `12절 요청 식별 - 같은 요청 키에 다른 좌석 집합`: `[A1, A2]` 뒤 같은 키로 `[A1, A3]`
  - `REQUEST_KEY_CONFLICT`
  - 선점 1건, A3에 연결이 없다
- **T11** `12절 요청 식별, 거절 사유 - 다른 열차에 같은 요청 키`: 기존 "매진된 다른 열차에 같은 요청 키" 테스트를 좌석으로 옮긴다
  - 열차 A에서 사용자가 키 k1로 `[A1]`, 1석 열차 B에서 다른 사용자가 `[A1]`, 사용자가 열차 B에 k1로 `[A1]`
  - 결과는 `REQUEST_KEY_CONFLICT`다(`SEAT_TAKEN`이 아니다. 요청 키 판정이 점유보다 앞)
  - 134~136행의 주석(비관적 락 방식과의 대비)은 좌석 방식의 이유로 고친다

**`hold/HoldReleaseTest` (순서를 정해 호출)**

- **T12** 기존 넷: H4 취소, 소유자 아님, H3 만료 경계, 만료 중복. 입력만 좌석으로 바꾼다. 기대값(잔여 10, 8, 8, 10)과 상태 단언은 그대로다.
- **T13** `12절 반환 뒤 이력, I7`: 2절 "반환된 선점의 이력과 새 주인"의 네 기대(연결 행 직접 확인, 원래 요청 키의 재전송 포함)

**`hold/ConcurrentHoldTest` (스레드로 동시 실행, `@RepeatedTest(20)`, 요청 수 8은 실험 2 문서 값 그대로)**

- **T14** `12절 같은 사용자의 동시 선점, I2`: 100석 열차에 같은 사용자가 8개 요청 키로 서로 다른 두 좌석씩(`[A1, A2]`, `[A3, A4]` …)
  - 예외 없음, 그 사용자의 `ACTIVE` 선점 2건, 잔여 96
  - 거절된 요청의 `hold`와 `hold_seat`가 없다(공용 검사 I1 (다)와 선점 수로 본다)
- **T15** `12절 같은 요청 키의 동시 요청, 5절, I9`: 같은 사용자·키·좌석 `[A1, A2, A3]`로 8개
  - 선점 1건, 모든 응답이 같은 선점 id, 잔여 97, 예외 없음

**`web/AvailableSeatsTest`, `web/MissingHeaderTest`, `web/ResponseMappingTest`**

- **T16** `AvailableSeatsTest` 두 개: 본문을 `{"seats": ["A1", "A2", "A3"]}`로 바꾸고 열차에 좌석을 넣는다. 기대(`availableSeats` 7, 없는 열차 404)는 그대로다.
- **T17** `MissingHeaderTest` 기존 하나: 본문을 `{"seats": ["A1", "A2"]}`로 바꾼다. 본문을 먼저 읽으므로 지금 본문(`{"seats": 2}`)이면 헤더 판정 전에 `INVALID_SEATS`가 된다 `[추론]`. 기대(헤더 사유 코드)는 그대로다.
- **T18** `MissingHeaderTest`에 하나를 더한다: `16절 좌석 목록 - 배열이 아닌 값, 누락, 문자열이 아닌 원소는 400 INVALID_SEATS`. 요청 셋(`{"seats": 3}`, `{}`, `{"seats": [null]}`)이다.
  - 명세 16절의 "배열이 아닌 값", "누락"은 HTTP 본문을 읽는 단계에서만 생긴다. 그래서 T2(서비스 계층)와 겹치지 않는다.
  - `[null]`은 T2의 대표 입력을 실제 HTTP 요청으로도 보낸다. T2의 서비스 직접 호출로는 JSON 역직렬화부터 오류 응답까지의 경로를 볼 수 없다(승인 때 정한 것).
- **T19** `ResponseMappingTest`:
  - "재고 부족 409 `NOT_ENOUGH_SEATS`" 사례를 "이미 점유된 좌석 409 `SEAT_TAKEN`"으로 바꾼다. 명세 16절의 응답 코드 표가 바뀐 것이다.
  - `Hold(...)`와 `HoldCreation.Created/Existing`, `HoldCancellation.Cancelled/Unchanged`의 입력을 새 형식에 맞춘다.
  - 성공 응답 사례(생성, 재전송, 취소, 재취소)에 본문의 `seats`와 `amount` 단언을 넣는다. 입력 좌석을 순서가 섞인 목록으로 주고 정렬된 목록을 기대한다. 사례 수는 22 그대로다.

### 지울 테스트 (수량 방식에만 해당)

- `ConcurrentHoldTest`의 "초과 판매"(20)와 "선점 생성과 선점 취소"(20). 좌석 기준의 "여러 사용자의 겹치는 좌석 집합", "선점 생성과 선점 취소"로 13-4b에서 다시 쓴다.
- `hold/ConditionalUpdateLockWaitTest`(1). 재고 차감 UPDATE에서 기다리는 경로가 없어진다. 좌석 연결 삽입의 락 대기로 13-4b에서 다시 쓴다.
- `hold/CancelLockWaitTest`(1). 취소가 열차 행을 잠그지 않게 되어 기다리는 문장이 없어진다. 13-4b에서도 옮기지 않는다(계획 6절).
- `HoldCreationTest`의 수량 사례 넷:
  - "수량이 양의 정수가 아니면" → T2
  - "판매 가능 수량이 부족하면" → T7, T8
  - "사용자 한도를 넘으면" → T6
  - "한도 초과와 재고 부족이 함께면" → T5
  - 이 넷은 지우지 않고 좌석 사례로 바뀐다. 이름과 입력, 기대 사유가 명세 12절의 새 표를 따른다.

### 13-4b에서 검증할 것 (이 단계에는 없다)

- 같은 좌석 동시 요청, 겹치는 좌석 집합, 같은 집합에 다른 순서, 여러 사용자의 겹치는 좌석 집합, 선점 생성과 선점 취소
- 좌석 연결의 삽입에서 기다린 선점 생성(락 대기, 순서 통제)
- 보호 장치를 뺀 변형 셋(이중 점유, 패자의 흔적, 삽입 순서)
- 13-4a가 닫힌 시점에는 좌석 경합 테스트가 없다(로드맵의 완료 기준).

### 입력을 바꾸는 테스트 (기대값 유지)

공용 검사의 I1 (가)와 좌석 번호 요청 때문에 아래 테스트는 입력이 바뀐다. 결제 결과, 상태, 잔여 수, 금액의 기대값과 단언은 고치지 않는다.

- **결제 테스트 셋** `payment/PaymentTest`, `payment/ConcurrentPaymentTest`, `payment/RecoveryTest`:
  - 열차를 `saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS.take(총 좌석 수), 50_000)`로 만든다.
  - 선점을 `listOf("A1", "A2")`로 만든다.
  - **잔여 수를 읽는 경로를 바꾼다.** 지금은 `trains.findById(...).availableSeats`(`PaymentTest.kt:203`, `ConcurrentPaymentTest.kt:201`, `RecoveryTest.kt:248`)를 읽는데, 이 열은 더 이상 갱신되지 않는다. `SeatStock.available(trainId)`를 읽는다(승인 때 정한 것 3).
  - 기대값은 그대로다: 8, 10, 98, 100, `PaymentTest.kt:82`의 금액 100,000(= 50,000 × 2).
- **선점을 서비스로 만드는 나머지 결제 테스트** `MyReservationsTest`, `RestartRecoveryTest`, `HttpPaymentConnectionTest`, `CoroutinePaymentConnectionTest`: 열차 생성과 선점 요청의 입력만 바꾼다.
- `hold/HoldReleaseTest`: 위 T12
- 열차를 만들지만 선점을 만들지 않는 `IsolationLevelTest`, 계약 테스트는 바꾸지 않는다 `[확인: 열차를 만들지 않는다]`.

### 테스트 구조

- 추상 클래스와 하위 클래스 세 쌍(`HoldCreationTest`/`ConditionalUpdateHoldCreationTest`, `ConcurrentHoldTest`/`ConditionalUpdateConcurrentHoldTest`, `AvailableSeatsTest`/`ConditionalUpdateAvailableSeatsTest`)은 각각 구체 클래스 하나로 합친다(승인 때 정한 것 1).
- 하위 클래스의 어노테이션(`@Import`, `@SpringBootTest`의 속성, `@AutoConfigureMockMvc`)을 그대로 옮기고 하위 클래스 셋을 지운다. 반복 횟수(`@RepeatedTest(20)`)와 요청 수도 그대로다. `protected open fun newTrain/availableSeats`는 일반 함수가 된다.

### 테스트 수

| 구분 | 클래스 | 테스트 |
|---|---|---|
| 지금(`472fc2d`) | 22 | 502 |
| `HoldCreationTest` 9 → 16 (T1, T2 여섯, T3~T11) | 0 | +7 |
| `HoldReleaseTest` 4 → 5 (T13) | 0 | +1 |
| `ConcurrentHoldTest` 80 → 40 (초과 판매, 생성과 취소 삭제) | 0 | −40 |
| 락 대기 테스트 둘 삭제 | −2 | −2 |
| `MissingHeaderTest` 1 → 2 (T18) | 0 | +1 |
| 하위 클래스 셋을 합침 | 0 | 0 |
| 13-4a 뒤 | 20 | 469 |

클래스 수는 하위 클래스를 합쳐도 같다. 합친 클래스가 하위 클래스 자리를 대신하기 때문이다.

### 스레드 테스트의 보호 장치를 뺀 변형

작업 규칙 6절은 스레드 테스트가 보호 장치를 뺀 구현에서 실패하는 것을 먼저 확인하라고 정한다. 계획 6절이 이 작업 지시로 넘긴 판단이고, 둘 다 실행한다(승인 때 정한 것 4).

- **변형 A** (T14, 권고 락): 쓰기 트랜잭션의 `lockUserTrain` 호출을 뺀다. T14는 서로 겹치지 않는 좌석을 쓰므로 점유가 끼지 않는다.
  - 같은 사용자의 동시 요청이 서로의 저장을 보지 못한 채 합계를 읽어, 4석 한도를 넘는 선점이 커밋될 수 있다 `[추론]`.
  - 보는 것: 그 사용자의 `ACTIVE` 선점이 2건을 넘는지, 잔여 96, 공용 검사의 I2
- **변형 B** (T15, 요청 키의 고유 제약): 작업 트리에 임시 마이그레이션 `V5`를 더해 `hold`의 `(user_id, request_key)` 고유 제약을 지운다. Testcontainers가 새로 만드는 테스트 DB에만 적용되고, 측정용 DB에는 적용하지 않는다. 권고 락과 좌석의 부분 고유 인덱스는 그대로 둔다.
  - 첫 선점 3석이 커밋된 뒤, 읽기 단계에서 기존 선점을 못 본 후발 요청은 쓰기 트랜잭션에서 자기가 저장한 3석까지 합쳐 6석을 보므로 `USER_LIMIT_EXCEEDED`가 될 수 있다. 이때도 최종 선점은 1건이고 잔여는 97일 수 있다.
  - 그래서 핵심 단언은 "8개 응답 모두가 성공해 같은 선점 id를 돌려준다"이다. 선점 1건과 잔여 97은 이 변형에서 통과할 수 있다.
- 각 변형을 따로 적용해 `@RepeatedTest(20)`을 실행하고, 20회 가운데 실제 실패 횟수와 깨진 단언을 기록한다. 인정 기준은 실험 2·3과 같은 20회 가운데 10회 이상이다. 기준에 못 미치면 테스트를 바꾸지 않고 관측한 결과를 그대로 보고한다.
- 변형은 커밋하지 않는다. 되돌린 뒤 `git status`와 `git diff`가 커밋할 변경 말고는 비어 있는 것을 확인해 보고한다(임시 `V5` 파일이 없는 것 포함). 실험 10 문서는 13-4b에서 만든다.

## 4. 후속 단계와의 경계

- **새 조회 API**(`GET /trains/{id}/seats`, `GET /holds/{id}`)는 13-4c다.
  - 이 단계에서 만드는 "선점의 좌석 번호 조회" 함수는 응답과 T13에 쓰는 내부 함수다. 경로는 만들지 않는다.
- **`available_seats`:** 컬럼, `Train.availableSeats`, `decrementIfAvailable`, `findByIdForUpdate`의 삭제는 13-5다.
  - 이 단계에서 main 코드는 그것들을 읽거나 부르지 않는다. 테스트 도우미 `saveTrainWithSeats`는 생성자 인자로 계속 넘긴다.
  - 13-5까지 그 열은 열차를 만들 때의 값으로 남는다. 갱신되지 않는다.
- **금액:** 이 단계의 금액은 13-3과 같은 `열차 단가 × 요청 좌석 수`이고, 선점을 저장할 때 기록한다.
  - 결제는 13-3에서 정한 `hold.amount`를 읽는다. `payment/` main 코드는 바꾸지 않는다.
  - 특등 50,000원, 일반 30,000원의 등급별 계산과 I10은 13-6이다.
- **작업 규칙 10절:** 로드맵대로 이 단계에서 절 전체를 지운다. 남은 수량 방식 코드가 없어지기 때문이다.

## 5. 허용 범위와 금지 범위

허용:

- `hold/`:
  - `HoldCreator.kt`: 시그니처와 주석
  - `ConditionalUpdateHoldCreator.kt`: 읽기 단계, 쓰기 트랜잭션, 이름(1번 판정에 따라)
  - `HoldTransactions.kt`: `findExisting`, `matchExisting`
  - `HoldService.kt`: `create`의 시그니처와 형식 검증, `cancel`의 좌석 번호 조회, `HoldRejection`, `HoldCreation`, `HoldCancellation`
  - `Hold.kt`: `lockUserTrain` 주석의 "조건부 UPDATE 방식" 문구만(동작 없음)
  - `SeatStock.kt`: 구현, 주석, 구현 이름
  - 새 파일 `SeatNumbers.kt`(좌석 번호 형식과 선점의 좌석 번호 조회)
  - `TransitionWriter.kt` 18행 주석 한 줄만: "선점 행을 잠근 뒤, 반환이 필요한 전이에서 그 선점의 좌석 연결을 비활성화한다"(승인 때 정한 것 5). 다른 줄은 바꾸지 않는다.
- `web/Controllers.kt`의 `HoldRequest`와 그 주석, `createHold` 본문. `web/ResponseMapping.kt`의 `HoldBody`, `holdBody`, 선점 생성·취소 응답의 대응
- `support/InvariantCheck.kt`의 I1 교체
- 3절 목록의 테스트 작성·수정·삭제, 결제 테스트 일곱의 입력과 잔여 수 읽기 경로
- `support/TrainFixture.kt`: 필요하면 열차 생성 도우미의 기본값 없는 보조 함수 하나. 명시적인 좌석 목록을 받는 원칙(계획 4절)은 그대로 둔다.
- CLAUDE.md 10절 삭제, 로드맵 13-4a 기록, 이 작업 지시의 상태
- 3절 변형 A·B를 작업 트리에서 적용하고 되돌리는 것(커밋하지 않음)

금지:

- 바뀌지 않는 파일(계획 6절): `payment/` main 코드 전부, `hold/Transition.kt`, `hold/TransitionWriter.kt`(18행 주석 한 줄 제외), `hold/ExpirationJob.kt`, `hold/ExpirationScheduler.kt`, `mock-pg/`. 이것들을 고쳐야 하면 멈추고 보고한다.
- 새 조회 경로(13-4c), `available_seats`와 `Train` 필드의 삭제(13-5), 등급별 단가와 I10(13-6)
- 좌석 경합 테스트, 락 대기 테스트, 13-4b의 변형 셋
- 3절 목록 밖의 테스트 추가. 남는 테스트의 기대값 변경(T19의 사유 코드 교체는 명세 16절이 바뀐 결과로 목록에 적은 것이다)
- 마이그레이션 추가·수정(변형 B의 임시 파일은 작업 트리에서만 쓰고 지운다)
- `application.yaml` 수정. `jackson.deserialization.accept-float-as-int`의 주석이 "소수 수량"을 가리키지만 바꾸지 않는다(4절 "알고 두는 것").
- `perf/`, 명세, ADR, 실험 문서 수정
- 의존성 추가와 버전 변경
- `git push`, 브랜치, tag, 이미 만든 커밋의 수정
- Docker 볼륨과 측정용 컨테이너를 손으로 만들거나 지우는 것

금지 범위의 것을 고쳐야 한다고 판단되면 고치지 말고 멈추고 보고한다.

## 6. 알고 두는 것

- **`application.yaml`의 `accept-float-as-int: false`:** 소수 수량을 정수로 받지 않으려는 설정이다. 좌석 목록에서는 쓰임이 없지만 해가 없다. 정리는 범위 밖이다.
- **`perf/`:** `perf/hold-creation.js`가 수량 본문을 보내므로 main에서는 `400 INVALID_SEATS`가 된다. 13-8에서 고친다(로드맵 533행).
- **삽입 순서:** `insert … select … order by s.id`가 그 순서로 행을 넣고 잠근다는 것은 `[추론]`이다(명세 8절). 13-4b의 락 대기 테스트와 변형 3이 본다.
- **변경 크기:** main은 생성과 반환 경로의 교체가 중심이고, 테스트는 `HoldCreationTest`를 다시 쓰고 결제 테스트 일곱의 입력을 바꾼다. 한 커밋으로 하되, 보고의 읽기 안내를 파일 순서대로 적는다.

## 7. 완료 기준

- `./gradlew build`가 두 모듈에서 성공한다.
- 루트 `:test`는 20개 클래스, 469개, 실패·오류·건너뜀 각 0이다(3절의 표). 승인 때 더한 확인은 기존 사례 안에 넣으므로 수가 바뀌지 않는다. 수가 다르면 차이를 설명하기 전에는 완료로 보지 않는다.
- 순차 사례 T1~T13이 좌석 방식으로 통과하고, 새 I1 검사(가~마)가 모든 통합·동시성 테스트 끝에서 통과한다.
- 거절된 요청이 `hold`와 `hold_seat`를 남기지 않는다(T2, T4~T8, T10, T14와 공용 검사).
- 결제 테스트는 결제 결과와 잔여 수, 금액의 기대값을 그대로 둔다. 결제 테스트 파일의 diff는 입력과 잔여 수 읽기 경로뿐이다.
- `payment/` main 코드, `Transition.kt`, `ExpirationJob.kt`, `ExpirationScheduler.kt`, `mock-pg/`의 diff가 없다. `TransitionWriter.kt`의 diff는 18행 주석 한 줄뿐이다.
- 선점 생성·반환·잔여 조회 경로가 옛 컬럼(`available_seats`)과 `decrementIfAvailable`, 열차의 `findByIdForUpdate`를 쓰지 않는다. 13-5까지 보존하는 `Train`의 매핑과 `TrainRepository`의 선언, 기존 마이그레이션은 정상이다(승인 때 정한 것).
- `NOT_ENOUGH_SEATS`가 `src/`에 없다.
- 좌석 경합 테스트와 락 대기 테스트가 없다.
- 3절 변형 A·B를 따로 실행해 20회 가운데 실패 횟수와 깨진 단언을 기록했고, 되돌렸다. 기준(10회)에 못 미치면 관측한 결과를 그대로 보고한다.
- SQL 로그로 확인한다:
  - 선점 생성의 쓰기 트랜잭션이 권고 락 → `insert into hold` → 합계 → `insert into hold_seat` 순서다
  - 생성과 반환이 `train`을 잠그거나 갱신하지 않는다
  - 반환이 `update hold_seat … where hold_id = ?`다
- CLAUDE.md 10절이 없다.
- 로드맵 13-4a에 기록이 있고 `[x]`다.

## 8. 검증 명령

- 빌드와 전체 테스트: `./gradlew build`
- 테스트 수: `build/test-results/test/*.xml`에서 클래스 수, `tests` 합, `failures`, `errors`, `skipped`
- 남은 참조:
  - `grep -rn "NOT_ENOUGH_SEATS\|decrementIfAvailable" src`
  - `grep -rn "availableSeats\|available_seats\|findByIdForUpdate" src/main` (`Train.kt`의 매핑·선언, `HoldRepository.findByIdForUpdate`와 그 호출, `TrainBody`의 응답 필드 이름, 기존 마이그레이션만 남아야 한다)
- 바뀌지 않는 파일: `git diff --stat -- src/main/kotlin/com/example/trainreservation/payment src/main/kotlin/com/example/trainreservation/hold/Transition.kt src/main/kotlin/com/example/trainreservation/hold/ExpirationJob.kt src/main/kotlin/com/example/trainreservation/hold/ExpirationScheduler.kt mock-pg`가 비어 있다. `git diff -- src/main/kotlin/com/example/trainreservation/hold/TransitionWriter.kt`가 18행 한 줄의 교체뿐이다.
- 결제 테스트의 diff: `git diff -- src/test/kotlin/com/example/trainreservation/payment`를 읽어 `assertEquals`의 기대값이 바뀌지 않았는지 본다.
- SQL 로그: 환경 변수 `LOGGING_LEVEL_ORG_HIBERNATE_SQL=debug`, `LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_JDBC_CORE=debug`, `LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_ORM_JPA=debug`로 `./gradlew :test --rerun --tests …HoldCreationTest --tests …HoldReleaseTest`를 돌린다. `NamedParameterJdbcTemplate`의 문장은 Hibernate 로그에 나오지 않으므로 JdbcTemplate 로그를 함께 켜고, 트랜잭션 구간을 가르려고 JPA 트랜잭션 관리자 로그를 켠다. 테스트 코드와 설정 파일은 바꾸지 않는다.
  - 패키지 단위로 켠다. Spring Boot는 환경 변수의 로거 이름을 소문자로 바꾸므로 `…JDBCTEMPLATE`처럼 클래스 이름으로 주면 맞는 로거가 없다(구현 중 확인).
  - `--rerun`을 준다. 환경 변수는 Gradle 작업의 입력이 아니어서, 코드가 같으면 테스트가 다시 돌지 않는다.
- 변형: 3절의 변형을 적용 → `./gradlew :test --tests "…ConcurrentHoldTest"` → 실패 횟수 기록 → 되돌림 → `git status`, `git diff`
- 실행 확인: `./gradlew :bootTestRun --args='--server.port=0'`로 떠서 시드 로그를 보고 끈다. Testcontainers 컨테이너 정리를 확인한다.

## 9. 작업 순서

작업 규칙 3절을 따른다.

1. 테스트 목록 승인(이 문서)
2. **시그니처만 먼저 바꾼다.**
   - 바꾸는 것: `HoldRequest`, `HoldCreator`, `HoldService.create`, `HoldCreation`, `HoldBody`, `HoldRejection`
   - 생성 구현의 내부는 임시로 좌석 수만 써서 옛 수량 경로를 탄다. 컴파일을 맞추기 위한 중간 상태이고 커밋하지 않는다.
3. 공용 검사의 I1을 교체하고, 3절의 테스트를 쓰고, 입력을 바꾼다.
4. **의도한 실패를 확인한다.** 전체 테스트를 돌려 아래를 기록한다.
   - 좌석 연결이 없어 실패하는 것: 새 I1 (다), T9의 연결 수
   - `SEAT_TAKEN`이 나오지 않아 실패하는 것: T7, T8
   - 좌석 집합 비교가 없어 실패하는 것: T10
   - 결제 테스트가 이 상태에서 어떻게 되는지도 기록만 한다.
5. 읽기 단계, 쓰기 트랜잭션, 반환, 잔여 수, 재전송 판정을 구현한다.
6. 전체 테스트를 돌린다. 결제 테스트가 실패하면 테스트와 오류를 보고하고, 원인은 확인한 범위까지만 적는다.
7. 변형 A·B를 따로 적용해 실행하고 되돌린다.
8. 7절·8절의 확인을 실행한다.
9. CLAUDE.md 10절을 지우고 로드맵을 고친다.

## 10. 커밋 단위

- 커밋은 하나다. main, 테스트, 공용 검사, CLAUDE.md, 로드맵 기록, 이 작업 지시를 담는다. 13-4b, 13-4c와 커밋을 나눈다(계획 6절).
- 9절 2번의 중간 상태와 변형은 커밋하지 않는다.
- 커밋 메시지에 도구 표시를 넣지 않는다(작업 규칙 4절).

## 11. 멈추고 보고할 조건

- 결제 테스트의 결제 결과·잔여 수·금액 기대값을 고쳐야 할 때
- 바뀌지 않는 파일을 고쳐야 할 때
- 9절 4번에서 테스트가 의도와 다른 이유로 실패하거나, 실패해야 할 것이 통과할 때
- 테스트 수가 7절과 다를 때
- `NamedParameterJdbcTemplate`의 쓰기가 JPA 트랜잭션과 함께 롤백되지 않는 것이 보일 때(T8)
- 명세나 계획과 다른 판단이 필요할 때

## 12. 보고 항목 (작업 규칙 8절)

1. 바꾼 파일과 요약
2. 명세 번호와 테스트의 대응: T1~T19와 지운 테스트
3. 실행한 명령과 결과: 두 모듈의 빌드, 루트 `:test`의 클래스·테스트·실패·오류·건너뜀, 9절 4번의 의도한 실패, 변형 A·B의 실패 횟수와 되돌린 뒤의 `git status`, grep, diff, SQL 로그의 해당 줄, `:bootTestRun`
4. 추측했거나 임의로 정한 것(응답 좌석 순서 포함)
5. 명세나 ADR의 변경 제안
6. 읽기 안내: `SeatNumbers.kt` → 생성 구현(읽기 단계, 쓰기 트랜잭션) → `HoldTransactions.kt` → `SeatStock.kt` → `ResponseMapping.kt`·`Controllers.kt` → `InvariantCheck.kt` → `HoldCreationTest.kt`. 이번 변경에서 처음 나온 Kotlin 문법과 Spring 기능

## 승인 때 정한 것

2026-12-09, 초안과 T1~T19를 승인하며 정한 것이다.

1. **구조와 이름.** `SeatStock`, `HoldCreator` 인터페이스는 유지한다. 구현은 `SeatHoldCreator`, `HoldCreationReads`, `HoldCreationWrites`, `HoldSeatStock`으로 바꾼다. 추상 테스트 클래스 세 쌍은 각각 구체 클래스 하나로 합치고 기존 테스트 설정과 반복 횟수를 유지한다.
2. **취소 응답.** 성공한 취소도 같은 `HoldBody`를 쓴다. `seats`는 취소한 선점의 원래 좌석 목록, `amount`는 저장된 `hold.amount`다. 좌석 목록 조회는 비활성 연결도 포함한다. 생성·재전송·취소 응답 모두 호차, 좌석 번호의 숫자 오름차순이다.
3. **결제 테스트의 잔여 수.** `PaymentTest`, `ConcurrentPaymentTest`, `RecoveryTest`는 `SeatStock.available(trainId)`를 쓴다. 결제 결과·잔여 수·금액의 기대값은 그대로다. T8과 T13은 연결 행의 존재와 활성 여부를 직접 확인한다.
4. **변형 A·B.** 둘 다 실행한다. A는 T14에서 권고 락을 빼고 4석 한도를 넘는 선점이 커밋되는지 본다. B는 새 테스트 DB에만 임시 V5로 요청 키 고유 제약을 지우고, 권고 락과 좌석 고유 인덱스는 유지한다. B의 핵심 단언은 8개 응답 모두가 성공해 같은 선점 id를 돌려주는가다. 각 변형을 따로 실행해 20회 가운데 실패 횟수와 깨진 단언을 기록하고, 10회에 못 미치면 관측한 결과를 그대로 보고한다.
5. **`TransitionWriter.kt`.** 18행 주석 한 줄을 "선점 행을 잠근 뒤, 반환이 필요한 전이에서 그 선점의 좌석 연결을 비활성화한다"로 고친다.

테스트 목록에 더한 확인(기존 사례 안에 넣으므로 수는 20개 클래스, 469개 그대로):

- T18에서 `[null]`을 실제 HTTP 요청으로도 보내 `400 INVALID_SEATS`를 확인한다. T19의 성공 응답 사례에 생성·재전송·취소 본문의 `seats`와 `amount` 단언을 넣는다.
- T13의 마지막에 갑이 원래 요청 키로 A1을 재전송하면 갑의 기존 `CANCELLED` 선점이 돌아오고 을의 A1 연결이 계속 활성인지 본다.
- 읽기 단계 문장 2에서 좌석 id와 등급을 함께 읽는다. 금액은 열차 단가 × 좌석 수이고 등급별 계산은 13-6이다.
- `available_seats` 참조 검사는 생성·반환·잔여 조회 경로가 옛 컬럼을 쓰는지로 판정한다. 13-5까지 보존하는 매핑과 기존 마이그레이션은 정상이다.
