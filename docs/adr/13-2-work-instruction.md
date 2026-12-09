# 13-2 작업 지시 · 옛 방식 제거

- 상태: 승인(2026-12-09)
- 날짜: 2026-12-09
- 기준: ADR 0013, 13단계 계획 7판 6절의 13-2와 표 아래의 503 관련 코드, 로드맵 13단계의 13-2 줄, 계획 15절 "13-0을 닫으며 정한 것" 10번
- 대조: 2026-12-09, `4214eb5` 시점의 저장소를 읽어 대조했다. 테스트 수는 같은 날 `./gradlew :test --rerun`의 결과다(34개 클래스, 718개, 실패 0) `[확인]`.

## 목적

수량 방식의 선점 생성에서 조건부 UPDATE 구현(ADR 0009) 하나만 남긴다. 비관적 락 방식과 Redis 방식의 구현·테스트·설정·의존성, `SEAT_STORE_UNAVAILABLE`과 503 응답 경로를 지운다. 작업 규칙의 해당 문구도 함께 지운다.

이 단계는 **삭제만** 한다. 새 기능과 새 테스트는 없다. 남는 코드의 동작은 바꾸지 않는다.

- 남는 수량 방식 코드는 `v1-quantity` 시점의 명세와 작업 규칙 10절을 따른다(작업 규칙 1절의 과도기 규칙). 조건부 UPDATE 방식의 읽기 단계는 지금처럼 재고·한도로 조기 거절한다. 명세 8절의 새 문장(읽기 단계는 한도와 점유를 판정하지 않는다)은 좌석 방식의 규칙이고, 13-4a에서 생성이 좌석 방식으로 바뀔 때 맞춘다.
- 이 단계에서 맞출 명세의 절은 없다. 명세 16절의 503은 13-0에서 이미 지웠다 `[확인]`. 이 단계는 코드를 그 상태에 맞춘다.

## 1. 지울 것과 바꿀 것 (실제 파일과 대조)

### main: 지울 파일

| 파일 | 줄 수 |
|---|---|
| `hold/PessimisticLockHoldCreator.kt` | 59 |
| `hold/RedisHoldCreator.kt` | 274 |
| `hold/RedisSeatStock.kt`(`SeatStoreUnavailableException`이 73행에 있다) | 73 |
| `hold/RedisSeatStore.kt` | 255 |
| `hold/RedisSeatStoreConfiguration.kt` | 21 |
| `hold/RedisStockResult.kt` | 37 |

로드맵의 "`Redis*.kt` 5개"는 위 다섯이다 `[확인]`.

### main: 방식 전환 설정을 걷어 낼 곳

지금 설정 `reservation.hold-creation`은 `application.yaml`에 없다. 값이 없으면 비관적 락 방식이 고른다(`PessimisticLockHoldCreator`의 `matchIfMissing = true`) `[확인]`. 그래서 지금 방식 설정을 주지 않은 테스트(아래 2절의 "방식이 바뀌는 테스트")는 비관적 락 방식으로 돈다.

- `hold/ConditionalUpdateHoldCreator.kt`: 세 빈(`ConditionalUpdateHoldCreator` 17행, `ConditionalUpdateReads` 51행, `ConditionalUpdateWrites` 109행)의 `@ConditionalOnProperty`와 4행의 import를 지운다. 이 방식이 늘 만들어진다.
- `hold/SeatStock.kt`: `TrainRowSeatStock`의 `@ConditionalOnExpression`(21행)과 import를 지운다. `SeatStock` 인터페이스는 남긴다. 구현이 하나가 되지만 13-4에서 좌석 방식으로 바뀌는 자리라 이 단계에서 합치지 않는다.
- `HoldCreator` 인터페이스도 남긴다. 같은 이유다.

### main: 503 경로

- `hold/HoldService.kt` 36~37행: `HoldRejection.SEAT_STORE_UNAVAILABLE`과 주석을 지운다.
- `web/Controllers.kt` 7행의 import, 77~79행의 `@ExceptionHandler(SeatStoreUnavailableException::class)`와 주석을 지운다.
- `web/ResponseMapping.kt` 36행의 분기를 지운다. 이 `when`에는 `else`가 없으므로 사유 값과 분기를 함께 지워야 컴파일된다(계획 6절 표 아래).
- `web/ResponseMapping.kt` 65~67행의 `seatStoreUnavailableResponse`와 주석을 지운다.
- 지운 뒤 `src/main`에 `SEAT_STORE_UNAVAILABLE`, `SERVICE_UNAVAILABLE`, `SeatStoreUnavailable`이 남지 않는다. 모의 PG 모듈(`mock-pg/`)이 장애 주입으로 돌려주는 503은 모의 PG의 계약(명세 11절)이라 대상이 아니다.

### main: 주석만 고칠 곳

지운 방식을 가리키는 문장만 고친다. 코드는 바꾸지 않는다.

- `hold/HoldCreator.kt` 5행 "설정 reservation.hold-creation으로 구현 하나를 고른다…", 10행 "두 생성 방식이 함께 쓴다"
- `hold/SeatStock.kt` 17행 "비관적 락 방식과 조건부 UPDATE 방식이 함께 쓰는 구현이다", 19행 "Redis 방식에서는 만들지 않는다…"
- `hold/ConditionalUpdateHoldCreator.kt` 94행 "Redis 방식의 읽기 단계도 같은 열을 읽는다"

### 설정과 의존성

- `src/main/resources/application.yaml`: `spring.data.redis` 블록 전체(`repositories.enabled: false`, `timeout: 1s`와 두 주석)를 지운다.
  - `spring.datasource.hikari.data-source-properties.ApplicationName`은 **남긴다**. 주석은 ADR 0010을 가리키지만 `perf/run-all.sh`(65, 330, 453, 637행)가 모든 방식의 측정에서 이 이름으로 세션을 찾는다 `[확인]`.
- `build.gradle.kts`: `implementation("org.springframework.boot:spring-boot-starter-data-redis")` 한 줄을 지운다. Redis 전용 테스트 의존성은 없다. Redis 컨테이너는 Testcontainers의 `GenericContainer`로 띄웠고, 그 의존성은 모의 PG 테스트가 계속 쓴다 `[확인]`.
- 의존성은 지우기만 하고 다른 것을 더하거나 버전을 바꾸지 않는다(작업 규칙 4절).

### 작업 규칙(CLAUDE.md)

로드맵의 "10절의 Redis·비관적 락 줄과 9절의 Redis 문장 둘"이다. 고친 뒤 10절에는 조건부 UPDATE 방식의 규칙만 남고, 그것은 13-4a에서 지운다. 바꿀 문장은 아래와 같다.

- 9절 168행: 둘째 문장 "Redis 방식의 통합 테스트는 Testcontainers로 Redis도 띄운다(13-2에서 Redis 코드를 지울 때까지)."를 지운다.
- 9절 184행: 마지막 문장 "측정용 Redis(`perf-redis`)는 예외로 지속성을 끄고 볼륨을 두지 않는다(ADR 0010)."를 지운다.
- 10절 188행(머리말):
  - 전: "아래는 수량 재고와 선점 생성의 세 방식(비관적 락, 조건부 UPDATE, Redis. ADR 0008, 0009, 0010)에만 해당하는 규칙이다. 그 구현은 `v1-quantity` tag에 있다. 좌석 방식(ADR 0013)의 작업에는 적용하지 않는다. main에서는 13-2에서 그 코드를 지운다. 지우기 전에 그 코드와 테스트를 건드릴 일이 있으면 이 규칙과 `v1-quantity` 시점의 명세를 따른다."
  - 후: "아래는 수량 재고의 조건부 UPDATE 방식(ADR 0008, 0009)에만 해당하는 규칙이다. 세 방식(비관적 락, 조건부 UPDATE, Redis)의 구현과 규칙은 `v1-quantity` tag에 있다. 좌석 방식(ADR 0013)의 작업에는 적용하지 않는다. main에는 13-2 뒤에 조건부 UPDATE 방식만 남고, 13-4a에서 그 코드를 지운다. 지우기 전에 그 코드와 테스트를 건드릴 일이 있으면 이 규칙과 `v1-quantity` 시점의 명세를 따른다."
- 10절 194행: 마지막 문장 "Redis 방식의 읽기 단계 합계는 Redis가 부족하다고 답했을 때 거절 사유를 고르는 데만 쓴다"를 지운다. 앞의 두 문장은 남는다.
- 10절 195~198행: Redis 방식의 네 줄을 지운다.
- 10절 202행: "선점 생성을 다루는 테스트…는 세 생성 방식(ADR 0009, 0010)에 같은 테스트를 돌린다…" 항목을 지운다. 방식이 하나다.
- 10절 203행(Redis 일시 정지 테스트 예외), 204행(Redis 방식의 I1 식)을 지운다.
- 10절 205행 "락 대기 테스트에서 기다리는 문장의 예는 재고 차감 UPDATE와 취소의 열차 행 잠금 조회다."는 남긴다.
- 10절 표 209행: "Redis 방식만: …" 부분을 지운다. 앞부분은 남긴다.
- 10절 표 210행: "같은 요청 키의 동시 요청(Redis 방식에서는 끝난 뒤의 R도 본다)" → "같은 요청 키의 동시 요청".
- 10절 표 211행:
  - 전: "재고 차감에서 기다린 선점 생성(조건부 UPDATE 방식만), 열차 재고 행에서 기다린 선점 취소(비관적 락 방식과 조건부 UPDATE 방식만). Redis 방식만: 생성 트랜잭션의 커밋 결과 불명, 쓰기 트랜잭션의 롤백 자체 실패, 취소 트랜잭션의 커밋 결과 불명. 커밋 결과 불명은 테스트 DB에만 만든 지연 제약 트리거로 COMMIT을 기다리게 하고, 운영 스키마는 바꾸지 않는다"
  - 후: "재고 차감에서 기다린 선점 생성, 열차 재고 행에서 기다린 선점 취소"

## 2. 테스트: 지울 것과 남길 것

새 테스트는 없다(작업 규칙 3절 1번의 목록은 "없음"이다). 테스트 수는 718에서 502가 된다(아래 표).

### 지울 것: 옛 구현에만 해당하는 사례

**비관적 락 방식의 하위 클래스 셋.** 본문이 없고, 공통 사례(추상 클래스)를 비관적 락 방식으로 돌리는 것뿐이다. 같은 사례가 조건부 UPDATE 하위 클래스에 남는다. 덧붙여 "설정을 주지 않으면 기본값으로 비관적 락을 고른다"를 지나는 경로도 함께 없어지는데, 그 기본값 자체가 없어지므로 남길 것이 아니다.

- `hold/PessimisticLockHoldCreationTest`(9)
- `hold/PessimisticLockConcurrentHoldTest`(80, `@RepeatedTest(20)` × 4)
- `web/PessimisticLockAvailableSeatsTest`(2)

**Redis 방식의 하위 클래스 셋.** 공통 사례를 Redis 방식으로 돌리면서 재고 키 적재(`newTrain` 재정의), R 읽기(`availableSeats` 재정의), 신뢰 표시 확인을 더한다. 더한 것은 모두 Redis 재고에 관한 것이다.

- `hold/RedisHoldCreationTest`(9)
- `hold/RedisConcurrentHoldTest`(80)
- `web/RedisAvailableSeatsTest`(2)

**Redis 방식에만 있는 경로의 테스트 여섯.** 명세 12절 "Redis 방식의 재고"(`v1-quantity` 시점)의 T1~T16과 접근 빈 수준의 사례다. 확보·되돌림·반환·신뢰 표시·재고 키·스크립트·커밋 결과 불명은 조건부 UPDATE 방식에 대응하는 경로가 없다.

- `hold/RedisCommitOutcomeTest`(3)
- `hold/RedisHoldCreationPathTest`(6)
- `hold/RedisIncompleteRunTest`(9)
- `hold/RedisPauseTest`(1)
- `hold/RedisSeatStockTest`(6)
- `hold/RedisSeatStoreTest`(8)

**Redis 테스트의 지원 코드 둘.**

- `hold/RedisStockFixture.kt`
- `RedisTestcontainersConfiguration.kt`

**503 사례 하나.** `web/ResponseMappingTest` 51행 `Case("재고 저장소를 쓸 수 없음", …, 503, "SEAT_STORE_UNAVAILABLE")`(23 → 22).

### 지울 것이 아닌지 따로 본 Redis 사례

Redis 테스트 가운데 이름이 공통 동작처럼 보이는 것이 있다. 아래처럼 판단했다.

- `RedisSeatStockTest`의 "H7 만료 후 확정 실패를 반영하면 커밋 뒤 R이 한 번 늘고…": 확인하는 것은 R(Redis 재고)이 한 번만 느는 것이다. H7 자체는 결제 쪽 테스트(`payment/PaymentTest`, `RecoveryTest`)가 맡고, 판매 가능 수량의 보존은 공용 검사의 I1이 맡는다 `[추론]`.
- `RedisSeatStockTest`의 취소·만료 중복(T6): 확인하는 것은 R의 중복 가산이 없는 것이다. 취소·만료의 중복 실행은 `hold/HoldReleaseTest`의 "만료 처리가 중복 실행된다"와 결제 쪽 테스트가 맡는다.
- `RedisSeatStoreTest`의 "16절 수량 - 9자리를 넘는 수량의 확보": Redis 스크립트의 입력 검증이다. 수량 형식은 `HoldCreationTest`의 "수량이 양의 정수가 아니면"이 맡는다.

### 남길 것: 조건부 UPDATE에서도 계속 검증할 공통 동작

**지금도 조건부 UPDATE 방식으로 도는 것.** 그대로 남는다. 아래 "고칠 곳"의 설정 문자열과 주석 말고는 바꾸지 않는다.

- `hold/ConditionalUpdateHoldCreationTest`(9): H1, 수량 거절, 없는 열차, 재고 부족, 한도 초과, 요청 키 재전송, 요청 키 충돌, 한도와 재고가 함께인 거절 사유, 다른 열차의 같은 요청 키
- `hold/ConditionalUpdateConcurrentHoldTest`(80): 초과 판매, 같은 사용자의 동시 선점, 같은 요청 키의 동시 요청, 선점 생성과 선점 취소
- `hold/ConditionalUpdateLockWaitTest`(1): 재고 차감에서 기다린 선점 생성
- `web/ConditionalUpdateAvailableSeatsTest`(2): 잔여 조회 200, 없는 열차 404

**방식이 바뀌는 테스트.** 설정을 주지 않아 지금은 비관적 락 방식으로 돌고, 13-2 뒤에는 조건부 UPDATE 방식으로 돈다. 테스트 코드는 바꾸지 않는다. 이 단계에서 공통 동작이 조건부 UPDATE 방식으로도 지켜지는지 처음 확인하는 곳이다.

- 선점을 서비스로 만드는 것: `hold/CancelLockWaitTest`(1), `hold/HoldReleaseTest`(4), `payment/ConcurrentPaymentTest`(80), `payment/CoroutinePaymentConnectionTest`(1), `payment/HttpPaymentConnectionTest`(1), `payment/MyReservationsTest`(1), `payment/PaymentTest`(7), `payment/RecoveryTest`(5)
- 선점 생성을 부르지 않지만 컨텍스트가 바뀌는 것: `web/MissingHeaderTest`(1), `IsolationLevelTest`(1), `train/SeatLayoutTest`(1), `payment/RestartRecoveryTest`(1), `payment/FakePaymentGatewayContractTest`(8), `payment/HttpPaymentGatewayContractTest`(8)
- 컨텍스트가 없는 것: `hold/DecideTest`(264), `payment/HttpPaymentGatewayTest`(3), `payment/HttpPaymentGatewayAwaitTest`(1), `web/ResponseMappingTest`(22)

**13-4a까지 유지하는 수량 방식의 경합·락 대기 테스트.** 13-4a에서 좌석 방식 사례로 바꾸거나 지운다. 13-2에서는 지우지 않는다.

- `ConcurrentHoldTest`의 "초과 판매"와 "선점 생성과 선점 취소"(조건부 UPDATE 하위 클래스로 남는다)
- `hold/ConditionalUpdateLockWaitTest`
- `hold/CancelLockWaitTest`. 클래스 주석대로 취소는 생성 구현을 부르지 않는다. 다만 준비 단계의 선점 하나를 서비스로 만들므로, 그 선점이 조건부 UPDATE 방식으로 만들어진다.

### 테스트 코드에서 고칠 곳

기대값, 단언, 테스트 본문은 고치지 않는다. 고치는 것은 아래뿐이다.

- **공용 검사 `support/InvariantCheck.kt`에서 Redis 분기를 지운다.** `RedisSeatStore`를 import하므로 지우지 않으면 컴파일되지 않는다.
  - 지울 것: 생성자의 `redis: ObjectProvider<StringRedisTemplate>`와 `holdCreation`(`@Value`), `assertAll`의 `keylessTrains` 매개변수와 그 `check`, `redisStock`, `TRAIN_SEATS`, `REDIS`, 관련 import, 머리 주석의 Redis 문장 셋
  - 바뀌는 것: I1은 늘 수량 식(`query("I1", I1)`)으로 본다. 지금 모든 비 Redis 테스트가 이미 그 식을 쓴다. `keylessTrains`를 넘기는 호출자는 지우는 Redis 테스트뿐이다 `[확인]`.
  - I2, I4, I6, I8, I9와 `checkI8`은 그대로다.
- **조건부 UPDATE 하위 클래스 넷에서 `reservation.hold-creation=conditional-update`를 뺀다.** 설정 키가 없어지므로 남기면 아무 뜻 없는 값이 된다. `logging.level…` 같은 다른 값은 그대로다. 아래 "정해 주실 것" 1번이다.
  - `hold/ConditionalUpdateHoldCreationTest` 11행, `hold/ConditionalUpdateConcurrentHoldTest` 11행, `hold/ConditionalUpdateLockWaitTest` 37행, `web/ConditionalUpdateAvailableSeatsTest` 12행
- **주석만 고칠 곳.**
  - `hold/HoldCreationTest` 16행, 152행
  - `hold/ConcurrentHoldTest` 19행, 131행
  - `web/AvailableSeatsTest` 17행, 59행
  - `hold/ConditionalUpdateLockWaitTest` 32행. 비관적 락 방식과의 대비는 "`v1-quantity`의 비관적 락 방식은…"처럼 과거로 적는다.
  - `hold/CancelLockWaitTest` 30행 "두 방식에 나눠 돌리지 않고"
  - `HoldCreationTest` 134~136행의 "지금 방식"은 비관적 락 방식을 가리킨다. 지금 방식이 조건부 UPDATE가 되므로 뜻이 뒤집히지 않게 고친다.
- 추상 클래스(`HoldCreationTest`, `ConcurrentHoldTest`, `AvailableSeatsTest`)와 하위 클래스 하나의 구조, 재정의되지 않게 되는 `protected open` 함수(`newTrain`, `availableSeats`)는 그대로 둔다. 합치는 것은 구조 변경이고, 13-4a에서 이 테스트들을 좌석 방식으로 옮길 때 정한다.

### 테스트 수

| 구분 | 클래스 | 테스트 |
|---|---|---|
| 지금(`4214eb5`) | 34 | 718 |
| 비관적 락 하위 클래스 셋 | −3 | −91 |
| Redis 하위 클래스 셋과 Redis 테스트 여섯 | −9 | −124 |
| `ResponseMappingTest`의 503 사례 | 0 | −1 |
| 13-2 뒤 | 22 | 502 |

## 3. 허용 범위와 금지 범위

허용:

- 1절의 main 파일 여섯 삭제와 1절에 적은 main 코드·주석의 수정
- `application.yaml`의 `spring.data.redis` 블록 삭제, `build.gradle.kts`의 Redis 스타터 한 줄 삭제
- 2절의 테스트 파일 열넷 삭제(테스트 열둘과 지원 코드 둘), `ResponseMappingTest`의 503 사례 한 줄 삭제
- 2절 "테스트 코드에서 고칠 곳"의 수정
- CLAUDE.md 9절·10절의 1절에 적은 문장
- 로드맵 13-2 기록

금지:

- 남는 코드의 동작 변경. `ConditionalUpdateHoldCreator`의 판정 순서, 읽기 문장, 쓰기 트랜잭션, `HoldService`, `TrainRowSeatStock`, 결제·만료·복구 코드가 모두 해당한다.
- 좌석 방식의 구현(13-3 이후). `HoldCreator`의 시그니처 변경, `hold.amount`, 좌석 연결 쓰기가 해당한다.
- 남는 테스트의 기대값·단언·본문 수정, 새 테스트 추가
- `SeatStock`·`HoldCreator` 인터페이스 정리, 추상 테스트 클래스 합치기
- `ApplicationName` 설정과 그 밖의 `application.yaml` 값 수정
- 의존성 추가, 버전 변경
- `perf/` 수정. `perf/run-all.sh`의 방식 인자(`--reservation.hold-creation=$METHOD`), `perf/invariants-redis.sql`, `perf/redis-rebuild.sh`는 `v1-quantity`의 측정 자산으로 그대로 둔다(아래 4절).
- 명세, ADR, 실험 문서 수정. ADR 0009·0010의 본문은 `v1-quantity`의 기록이다.
- 마이그레이션 수정
- `git push`, 원격 추가, 브랜치 생성, tag 조작, 이미 만든 커밋의 수정
- Docker 컨테이너, 볼륨을 손으로 만들거나 지우는 것. `perf-redis` 같은 측정용 자원이 남아 있어도 지우지 않는다. 있으면 이름만 보고한다.

금지 범위의 것을 고쳐야 한다고 판단되면 고치지 말고 멈추고 보고한다.

## 4. 알고 두는 것

- **`perf/run-all.sh`의 방식 인자:** 13-2 뒤 main에서 `perf/run-all.sh pessimistic-lock`을 실행하면 인자가 무시되고 조건부 UPDATE 방식으로 돈다. 측정은 테스트가 아니고 `./gradlew build`에 들어가지 않는다. 수량 방식의 재측정은 `v1-quantity` tag에서 한다. 좌석 방식의 측정 스크립트는 13-8에서 정한다.
- **`ApplicationName` 주석:** ADR 0010을 가리키는 주석이 남는다. 설정을 쓰는 곳이 `perf/`라서 그대로 둔다.

## 5. 완료 기준

- `./gradlew build`가 성공한다.
- 전체 테스트가 22개 클래스, 502개 테스트, 실패 0이다(2절의 표). 수가 다르면 차이를 설명하기 전에는 완료로 보지 않는다.
- `src/`에 아래가 남지 않는다(아래 검증 명령의 grep).
  - `PessimisticLockHoldCreator`, `Redis`로 시작하는 클래스·파일
  - `reservation.hold-creation`, `hold-creation=`
  - `SEAT_STORE_UNAVAILABLE`, `SeatStoreUnavailable`, `SERVICE_UNAVAILABLE`
  - 코드와 주석의 `redis`/`Redis`. 예외: 없음 `[추론]`. 남는 것이 있으면 위치를 보고한다.
- 런타임 클래스패스에 Redis 클라이언트(`lettuce`, `spring-data-redis`)가 없다.
- `HoldCreator`의 구현 빈이 `ConditionalUpdateHoldCreator` 하나다. 위 grep과 컨텍스트 시작(전체 테스트의 통과)으로 본다.
- CLAUDE.md 9절·10절이 1절의 "후" 문장과 같다.
- 로드맵 13-2에 기록이 있고 `[x]`다.

## 6. 검증 명령

- 빌드와 전체 테스트: `./gradlew build`(두 모듈. `:test`가 함께 돈다)
- 테스트 수 확인: `build/test-results/test/*.xml`의 `testsuite`에서 클래스 수와 `tests` 합, `failures`, `errors`를 센다.
- 남은 참조 확인:
  - `grep -rn -i "redis" src build.gradle.kts`
  - `grep -rn "PessimisticLock\|hold-creation\|SEAT_STORE_UNAVAILABLE\|SeatStoreUnavailable\|SERVICE_UNAVAILABLE" src`
- 의존성 확인: `./gradlew :dependencies --configuration runtimeClasspath`에서 `redis`, `lettuce`가 없는지 본다.
- 실행 확인: `./gradlew :bootTestRun --args='--server.port=0'`로 떠서 시드 로그(`초기 열차`)가 나오는지 본다. Redis 설정이 없어도 컨텍스트가 뜨는지 보는 것이다. 8080은 Docker 백엔드가 쓰고 있어 포트를 바꾼다(13-1 기록). 확인 뒤 끈다.

## 7. 작업 순서

삭제만 하는 단계라 작업 규칙 3절의 "의도한 실패"는 없다. 대신 아래 순서로 한다.

1. Redis·비관적 락 테스트 파일과 지원 코드를 지운다. `InvariantCheck`의 Redis 분기를 지운다.
2. main의 여섯 파일을 지우고, 설정 조건·503 경로·주석을 고친다.
3. `application.yaml`과 `build.gradle.kts`를 고친다.
4. 조건부 UPDATE 하위 클래스의 설정 문자열과 테스트 주석을 고친다.
5. `./gradlew build`와 6절의 확인을 실행한다.
6. CLAUDE.md와 로드맵을 고친다.

## 8. 커밋 단위

- 커밋은 하나다. 코드 삭제, 설정·의존성, 테스트, CLAUDE.md, 로드맵 기록, 이 작업 지시를 담는다.
- 중간 상태(테스트만 지운 상태, main만 지운 상태)는 컴파일되지 않거나 테스트 수가 맞지 않으므로 나눠 커밋하지 않는다.
- 커밋 메시지에 도구 표시를 넣지 않는다(작업 규칙 4절).

## 9. 멈추고 보고할 조건

- 2절의 "방식이 바뀌는 테스트" 가운데 하나라도 실패할 때. 비관적 락 방식에서 통과하던 공통 동작이 조건부 UPDATE 방식에서 깨진 것이다. 다시 돌려 통과시키고 넘어가지 않고, 실패 내용을 그대로 보고한다. 테스트나 구현을 고쳐 맞추지 않는다.
- 남는 테스트의 기대값이나 본문을 고쳐야 할 때.
- 남는 main 코드의 동작을 고쳐야 컴파일되거나 테스트가 통과할 때.
- 테스트 수가 502와 다를 때.
- 1절에 없는 곳에서 Redis나 비관적 락 방식에 기대는 코드가 나올 때.
- 의존성을 지운 뒤 다른 의존성이 필요해질 때.
- 명세나 계획과 다른 판단이 필요할 때.

## 10. 보고 항목 (작업 규칙 8절)

1. 바꾼 파일과 요약(지운 파일, 고친 파일)
2. 명세 번호와 테스트의 대응 표: 새 테스트는 없다. 지운 테스트 클래스와 테스트 수, 남긴 공통 동작의 클래스
3. 실행한 명령과 결과: `./gradlew build`, 클래스 수와 테스트 수, grep과 의존성 확인의 출력, `:bootTestRun`의 시드 로그
4. 추측했거나 임의로 정한 것
5. 명세나 ADR의 변경 제안
6. 읽기 안내: 어느 파일부터 읽으면 되는지(`ConditionalUpdateHoldCreator.kt`, `ResponseMapping.kt`, `InvariantCheck.kt`)

그 밖에 붙일 것:

- CLAUDE.md의 바뀐 문장과 원문
- "방식이 바뀌는 테스트"가 조건부 UPDATE 방식으로 통과한 것
- 남아 있는 측정용 Docker 자원의 이름(있으면)
- 작업 트리가 깨끗한지(`git status`)

## 승인 때 정한 것 (2026-12-09)

1. 조건부 UPDATE 하위 클래스 넷에서 `reservation.hold-creation=conditional-update`를 뺀다. 구현이 하나로 정해져 이 설정의 역할이 끝났다. 각 테스트의 컨텍스트 구성, 로그 설정, 기대값과 단언은 유지한다.
2. `SeatStock`·`HoldCreator` 인터페이스와 추상 테스트 클래스는 유지한다. 구조 통합 여부는 13-4a에서 좌석 방식으로 전환할 때 판단한다.
3. `InvariantCheck`에서는 Redis 전용 분기와 인자를 지우고 기존 DB 수량식 I1을 유지한다.
4. 503 제거 범위는 예매 서버의 `SEAT_STORE_UNAVAILABLE` 응답 경로다. 모의 PG의 장애 주입용 503과 관련 결제 테스트는 유지한다.
5. 초과 판매, 생성·취소 경합, 두 락 대기 테스트는 계획대로 13-4a까지 유지한다.
6. 완료 보고에는 두 모듈의 `./gradlew build` 성공 여부와 루트 `:test`의 22개 클래스·502건, 실패·오류·건너뜀 각 0건을 구분해 적는다. 기본 구현이 바뀌는 테스트에서 실패하면 해당 테스트와 오류를 보고하고, 원인은 확인된 범위까지만 적는다.
7. 커밋은 하나로 하고 승인된 작업 지시와 로드맵 기록을 담는다.
