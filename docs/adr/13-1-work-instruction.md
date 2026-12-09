# 13-1 작업 지시 · 스키마 추가와 픽스처

- 상태: 승인(2차 초안, 2026-12-09)
- 날짜: 2026-12-09
- 기준: ADR 0013, 13단계 계획 7판 4절("좌석 구성", "스키마")과 6절의 13-1, 로드맵 13단계의 13-1 줄
- 2차에서 바꾼 것: 아래 "정한 것"의 넷과 스키마 검증 문구를 반영했다.
- 승인 때 더한 것: `LocalSeedData`는 두 열차와 각 좌석 1,000개를 한 트랜잭션으로 커밋한다. 기존 트랜잭션이 이 범위를 보장하지 않으면 로컬 시드 실행 경로에서 범위를 잡는다. 보고에 트랜잭션의 시작과 끝을 한 줄로 적는다. 시드 열차의 등급별 단가(경부선·호남선 모두 특등 50,000원, 일반 30,000원)는 13-6에서 넣는다.

## 목적

좌석 방식에 필요한 표와 엔티티, 테스트 도우미를 **추가만** 한다. 선점 생성, 반환, 응답, 불변 조건 공용 검사는 바꾸지 않는다. 이 단계가 끝나도 애플리케이션의 동작은 수량 방식 그대로다.

로드맵 13-1 줄의 범위는 다섯이다.

- `V3__seat.sql`(`seat`, `hold_seat`, 부분 고유 인덱스)
- `Seat` 엔티티
- 열차와 좌석을 함께 만드는 테스트 도우미(좌석 번호 목록을 받는다)
- `LocalSeedData`
- "시드 좌석 구성" 사례

이 단계에서 맞출 명세의 절(작업 규칙 1절의 과도기 규칙)은 아래 셋이다. 나머지 절은 13-2 이후에 맞춘다.

- 1절: "좌석"과 "좌석 등급"의 정의
- 6절: I11. 검증 수단은 DB의 CHECK 제약이다
- 12절 "좌석 구성, 반환, 금액"의 첫 줄: 1,000석 열차를 초기 데이터로 넣는다

`hold_seat`와 부분 고유 인덱스는 만들기만 하고 쓰지 않는다. 6절 I1의 (가)~(마)는 13-4a에서 공용 검사에 들어간다.

## 정한 것 (2026-12-09, 1차 초안의 "정해 주실 것"에 대한 판정)

1. **기존 테스트의 `truncate` 세 곳은 고친다(A안).** 세 곳의 표 목록에 `hold_seat, seat`를 명시적으로 더한다. 13-1에서 허용하는 기존 테스트 수정은 이 세 곳의 초기화 SQL뿐이다. 문장에 이미 있는 다른 표(`mock_pg.payment`)는 그대로 두고, `cascade` 같은 옵션을 새로 붙이지 않는다. 테스트의 기대값과 단언은 고치지 않는다.
2. **`SeatRepository`는 13-1에서 만들지 않는다.** main에는 `Seat` 엔티티와 `SeatGrade`만 둔다. 테스트 도우미는 `JdbcTemplate`으로 좌석을 넣고, `LocalSeedData`도 같은 도우미를 쓴다.
3. **시드 단가는 그대로 둔다.** 경부선 59,800원, 호남선 52,900원이다. 열차마다 1,000석(특등 250석, 일반 750석)으로 만든다.
4. **스키마 검증은 통과 여부만 기록한다.** 지금의 `Seat` 엔티티 매핑과 V3의 `car varchar(1)` 조합에서 `ddl-auto: validate`가 통과하는지 확인한다. 다른 컬럼 타입과 비교하는 실험은 하지 않는다.

## 허용 범위와 금지 범위

허용:

- 새 마이그레이션 `src/main/resources/db/migration/V3__seat.sql`. 내용은 계획 4절 "스키마"의 SQL 그대로다.
- 새 main 파일 `train/Seat.kt`: `Seat` 엔티티와 등급 `SeatGrade`(`STANDARD`, `FIRST`). 저장소 인터페이스는 두지 않는다.
- 새 테스트 도우미 `support/TrainFixture.kt`(아래 "테스트 도우미").
- `LocalSeedData.kt` 수정: 두 열차를 도우미로 1,000석씩 만든다.
- 기존 테스트의 초기화 SQL 세 곳 수정(위 "정한 것" 1번):
  - `payment/ConcurrentPaymentTest.kt:82`: `truncate table reservation, payment_attempt, hold, train, mock_pg.payment` → `truncate table reservation, payment_attempt, hold_seat, seat, hold, train, mock_pg.payment`
  - `payment/RecoveryTest.kt:81`: 위와 같다.
  - `hold/RedisHoldCreationTest.kt:58`의 상수 `TRUNCATE`: `truncate table reservation, payment_attempt, hold, train` → `truncate table reservation, payment_attempt, hold_seat, seat, hold, train`. 이 상수는 그 파일과 다른 Redis 테스트 여섯 파일이 쓴다. 쓰는 쪽은 고치지 않는다.
- 새 테스트 하나(아래 "테스트 목록").
- 로드맵의 13-1 기록. 계획 4절의 `[미확인]`(collation)과 `[추론]`(`varchar(1)`) 표시를 확인 결과에 맞춰 고치는 것.

금지:

- 기존 main 코드 수정. `Train.kt`, `hold/`, `payment/`, `web/`, `application.yaml`, `build.gradle.kts`가 모두 해당한다.
- `SeatRepository`를 비롯한 새 저장소 인터페이스.
- 위 세 곳의 초기화 SQL 밖의 기존 테스트 코드와 기대값 수정. `support/InvariantCheck.kt`도 해당한다.
- V1, V2 마이그레이션 수정.
- `perf/` 수정.
- 명세와 ADR 수정.
- 계획 4절의 SQL과 다른 스키마(컬럼 이름, 타입, 제약).
- `git push`, 원격 추가, 브랜치 생성, tag 조작, 이미 만든 커밋의 수정.
- Docker 컨테이너, 볼륨, 데이터베이스를 손으로 만들거나 지우는 것. Testcontainers가 테스트와 `:bootTestRun`에서 만들고 치우는 것은 예외다.

금지 범위의 것을 고쳐야 한다고 판단되면 고치지 말고 멈추고 보고한다.

## 1. 만들 것

### 마이그레이션

- 번호는 V3이다. 지금 V1(`V1__init.sql`)과 V2(`V2__mock_pg.sql`)가 있다 `[확인]`.
- 파일은 `V3__seat.sql`이다. 계획 4절의 `seat`, `hold_seat`, `hold_seat_active_seat_key`를 그대로 넣는다.
- 호차 범위는 `ascii(car) between 65 and 84`로 검사한다.
- 등급 조건은 `check ((grade = 'FIRST') = (ascii(car) between 65 and 69))`이다. I11이 이 제약이다.
- 백필은 넣지 않는다(결정 10). 기존 열차에는 좌석 행이 생기지 않는다.

### `Seat` 엔티티

- 필드는 `trainId: Long`, `car: String`, `no: Int`, `grade: SeatGrade`, `id: Long?`이다. `Hold`처럼 열차를 id로 가리키고, 연관 매핑은 쓰지 않는다.
- data class로 만들지 않는다(작업 규칙 7절).
- `grade`는 문자열로 저장한다(`@Enumerated(EnumType.STRING)`).
- 13-1에서 이 엔티티를 읽거나 쓰는 코드는 없다. `ddl-auto: validate`가 엔티티와 V3를 대조하는 데만 쓰인다.
- 스키마 검증: 지금의 `Seat` 엔티티 매핑과 V3의 `car varchar(1)` 조합에서 `ddl-auto: validate`가 통과하는지 확인한다. 실행 뒤 실제 통과 여부를 기록하고, 계획 4절의 `[추론]` 표시를 그 결과로 고친다. 다른 컬럼 타입과 비교하지 않는다.

### 테스트 도우미

함수 하나와 상수 하나만 둔다. 범용 테스트 도구(작업 규칙 6절)로 키우지 않는다.

```kotlin
// support/TrainFixture.kt
// 좌석 번호 목록으로 열차와 좌석을 함께 만든다. 기본 구성을 두지 않는다. 사례마다 필요한 좌석이 테스트에 드러나게 한다(계획 4절).
fun saveTrainWithSeats(trains: TrainRepository, jdbc: JdbcTemplate, seatNumbers: List<String>, unitPrice: Long): Train

// 1,000석 열차의 좌석 번호(A1~A50, ..., T1~T50). 시드와 시드 좌석 구성 테스트가 같은 목록을 쓴다.
val ALL_SEAT_NUMBERS: List<String>
```

- 열차는 지금처럼 `TrainRepository`로 `Train(totalSeats = 목록 길이, availableSeats = 목록 길이, unitPrice)`를 저장한다. `Train.kt`와 `TrainRepository`는 고치지 않는다.
- 좌석은 `JdbcTemplate`으로 번호마다 한 행을 넣는다. 문장은 `insert into seat (train_id, car, no, grade) values (?, ?, ?, ?)`이고, 1,000석을 한 번의 일괄 실행(`batchUpdate`)으로 보낸다.
- 등급은 호차로 정한다(A~E는 `FIRST`, F~T는 `STANDARD`). 넣는 값은 `SeatGrade`의 이름이다. 도우미가 틀리면 V3의 CHECK가 삽입을 거절한다.
- 번호 해석("A1" → 호차 `A`, 번호 1)은 도우미 안에 둔다. 13-4a에서 main에 좌석 번호 형식 검증(명세 16절)이 생기면 그것을 쓰도록 바꿀 수 있다.
- 13-4a에서 옮겨 올 테스트를 전제로 만든다.
  - 13-4a에서 생성 시그니처가 좌석 목록으로 바뀌면, 선점을 만드는 기존 테스트의 열차에 좌석 행이 있어야 한다.
  - 새 I1 (가)("열차마다 좌석 행 수가 총 좌석 수와 같다")도 좌석 없는 열차를 위반으로 잡는다.
  - 그래서 13-2 뒤에 남는 테스트의 `Train(...)` 생성을 이 함수로 바꾼다. 도우미가 `JdbcTemplate`을 받으므로, 옮겨 올 12개 파일 가운데 지금 `JdbcTemplate`을 쓰지 않는 8개(`HoldCreationTest`, `HoldReleaseTest`, `AvailableSeatsTest`, 결제 다섯 파일)는 13-4a에서 주입을 하나 더한다 `[확인: 2026-12-09 grep]`.
- 옮겨 올 곳은 `grep "Train(total"` 기준으로 12개 파일, 34곳이다 `[확인: 2026-12-09 grep]`. 13-2에서 지울 Redis·비관적 락 테스트와 `LocalSeedData`는 뺀 수다.
  - 파일별 곳 수: `hold/HoldCreationTest` 11, `hold/ConcurrentHoldTest` 6, `hold/HoldReleaseTest` 6, `web/AvailableSeatsTest` 3, `web/MissingHeaderTest` 1, `payment/` 일곱 파일(`ConcurrentPaymentTest`, `CoroutinePaymentConnectionTest`, `HttpPaymentConnectionTest`, `MyReservationsTest`, `PaymentTest`, `RecoveryTest`, `RestartRecoveryTest`) 각 1.
  - 13-4a에서 지울 테스트(`ConcurrentHoldTest`의 둘, 락 대기 테스트 둘)의 몫이 들어 있어 실제로는 이보다 적다.
  - 대부분 클래스마다 있는 `newTrain` 도우미를 거치므로, 그 도우미를 고치면 정리되는 곳이 많다 `[추론]`.
- 13-5에서 `available_seats`를 지울 때 이 함수 안의 한 줄만 고치면 되도록, 옮겨 온 테스트는 `Train(...)`을 직접 부르지 않게 한다. 계획 4절이 말한 "`Train(...)` 호출 77곳" 부담이 여기서 줄어든다 `[추론]`.

### `LocalSeedData`

- 두 열차(경부선, 호남선)를 `saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS, unitPrice = 지금 값)`로 만든다. `JdbcTemplate`은 빈 메서드의 인자로 받는다.
- 총 좌석이 100에서 1,000으로 바뀐다(계획 4절 "좌석 구성"과 명세 12절). 열차마다 특등 250석, 일반 750석이다.
- 단가는 지금 값(경부선 59,800, 호남선 52,900)을 그대로 둔다. 시드 단가(30,000 / 50,000)는 13-6이다.
- 열차가 이미 있으면 넣지 않는 동작과, `local` 프로필에서만 돌아 테스트 DB에는 들어가지 않는다는 것은 그대로다.

## 2. 테스트 목록 (작업 규칙 3절 1번)

새 테스트는 하나다.

- **`train/SeatLayoutTest`의 `12절 좌석 구성 - 1,000석 열차를 초기 데이터로 넣으면 좌석 행 수 1,000, 특등 250석, 일반 750석`**
  - 대응: 명세 12절 "좌석 구성, 반환, 금액"의 첫 줄. 6절 I11(제약이 거절하지 않는 것으로 함께 본다).
  - 방법: `LocalSeedData`와 같은 호출(`saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS, ...)`)로 열차 하나를 만든다. 그 열차의 `seat` 행을 `JdbcTemplate`으로 등급별로 센다.
  - 기대값(명세 12절, 계획 4절에서 계산): 전체 1,000. `FIRST` 250(A~E 5량 × 50석). `STANDARD` 750(F~T 15량 × 50석).
  - 끝에 불변 조건 공용 검사를 실행한다. 공용 검사는 지금의 수량 I1을 본다. 이 열차는 선점이 없고 총 좌석과 잔여가 같으므로 통과해야 한다.
  - 의도한 실패(작업 규칙 3절 3번): 테스트와 도우미, 엔티티를 먼저 쓰고 V3 없이 이 테스트만 실행한다. 기대하는 실패는 스키마 검증이 `seat` 테이블 없음으로 컨텍스트 시작에 실패하는 것이다. 다른 이유로 실패하면 멈추고 보고한다.

더하지 않는 것은 다음과 같다.

- 도우미가 작은 좌석 목록으로 열차를 만드는지 보는 테스트: 대응할 명세 번호가 없고, 작업 규칙 6절 "프레임워크 동작 확인"에 가깝다.
- 잘못된 호차·번호·등급을 넣어 CHECK가 거절하는지 보는 테스트: I11의 검증 수단은 제약 자체이고 공용 검사가 아니다. 대응할 12절 상황도 없다.
- `hold_seat`의 테스트: 13-4a, 13-4b에서 쓴다.
- `truncate` 세 곳의 테스트: 기존 테스트가 그대로 통과하는 것으로 본다.

## 3. collation 확인 (계획 4절의 `[미확인]`)

계획 4절은 "호차 범위를 `car between 'A' and 'T'`로 쓰지 않는다. 문자열 비교는 collation에 따라 소문자를 통과시킬 수 있다 `[미확인]`"이라고 적었다.

V3는 `ascii()`를 쓰므로 결과에 영향이 없다. 그래도 그 근거를 확인해 표시를 고친다. 테스트를 더하지 않고, 컨테이너를 따로 만들지 않는 방법이다.

1. `./gradlew :bootTestRun`으로 애플리케이션을 띄운다. Testcontainers가 테스트와 같은 이미지(`postgres:18`)의 컨테이너를 만들고, `local` 프로필이라 `LocalSeedData`가 돈다.
2. 떠 있는 동안 `docker ps --filter ancestor=postgres:18`로 그 컨테이너를 찾는다. 별도 연결에서 읽기 전용 질의만 실행한다.
   - `select datcollate, datlocprovider from pg_database where datname = current_database();`
   - `select c, c between 'A' and 'T' as by_between, ascii(c) between 65 and 84 as by_ascii from (values ('a'), ('b'), ('t'), ('A'), ('T'), ('U')) v(c);`
   - `select train_id, grade, count(*) from seat group by train_id, grade order by 1, 2;`
3. 애플리케이션을 끝낸다. 컨테이너는 Testcontainers가 치운다. 볼륨과 다른 컨테이너는 건드리지 않는다.

- 기대: 기본 collation이 `en_US.utf8`이면 `'b'`처럼 `A`와 `T` 사이에 정렬되는 소문자가 `between`을 통과하고 `ascii`는 통과하지 못한다 `[추론]`.
- 결과가 어느 쪽이든 계획 4절의 표시를 `[확인]`으로 고치고 결과를 한 줄 적는다. 결과가 `ascii()`를 쓸 이유를 없애더라도 V3는 바꾸지 않고 보고만 한다.
- 3번 질의는 `LocalSeedData`가 실제로 두 열차에 1,000석씩, 특등 250, 일반 750을 넣었는지 본다. 테스트가 아니라 확인 기록이다.
- Docker가 실행 중이어야 한다. 2026-12-09 지금은 Docker API에 연결되지 않는다 `[확인]`. 시작 전에 소유자가 Docker Desktop을 띄운다.

## 4. 실행 명령

- 새 테스트만: `./gradlew test --tests "com.example.trainreservation.train.SeatLayoutTest"`
- 빌드: `./gradlew build`
- 전체 테스트: `./gradlew test`. 두 모듈에 돈다. Redis 방식 테스트도 아직 있다(13-2에서 지움). `truncate` 세 곳을 쓰는 테스트가 여기서 통과하는지 본다.
- 로컬 실행(3절): `./gradlew :bootTestRun`

## 5. 커밋 단위

- 커밋은 하나다. V3, `train/Seat.kt`, `support/TrainFixture.kt`, `LocalSeedData.kt`, `train/SeatLayoutTest.kt`, `truncate` 세 곳, 로드맵 13-1 기록, 계획 4절의 두 표시를 담는다.
- 커밋 메시지에 도구 표시를 넣지 않는다(작업 규칙 4절).

## 6. 멈추고 보고할 조건

- 위 `truncate` 세 곳 밖의 기존 테스트 코드나 기대값을 고쳐야 할 때.
- `truncate` 세 곳에 `hold_seat, seat`를 더해도 그 테스트가 통과하지 않을 때.
- 기존 main 코드(`Train.kt` 포함)나 `application.yaml`을 고쳐야 할 때.
- 저장소 인터페이스 없이는 도우미나 `LocalSeedData`를 쓸 수 없다고 판단될 때.
- `ddl-auto: validate`가 통과하지 않을 때. 엔티티 쪽 매핑만으로 맞출 수 있으면 그렇게 하고 보고한다. V3의 컬럼 타입을 계획 4절과 다르게 해야 하면 멈춘다.
- 새 테스트가 의도한 이유와 다른 이유로 실패할 때.
- 전체 테스트에서 이 변경과 무관해 보이는 실패가 나올 때. 다시 돌려 통과시키고 넘어가지 않고, 실패 내용을 그대로 보고한다.
- 명세나 계획과 다른 판단이 필요할 때.

## 7. 보고 항목 (작업 규칙 8절)

1. 바꾼 파일과 요약
2. 명세 번호와 테스트의 대응 표(새 테스트 하나)
3. 실행한 명령과 결과: 새 테스트의 의도한 실패와 통과, `./gradlew build`, `./gradlew test`(실행 수, 실패 수)
4. 추측했거나 임의로 정한 것
5. 명세나 ADR의 변경 제안
6. 읽기 안내: 어느 파일부터 읽으면 되는지, 처음 나온 Kotlin 문법과 Spring 기능

그 밖에 붙일 것:

- `truncate` 세 곳의 변경 전후 문장
- 3절 collation 확인의 질의 결과(원문)와 계획 4절에서 고친 표시
- `LocalSeedData`의 실제 삽입 결과(3절 3번 질의)
- `ddl-auto: validate`의 실제 통과 여부와 계획 4절에서 고친 표시
- 작업 트리가 깨끗한지(`git status`)
