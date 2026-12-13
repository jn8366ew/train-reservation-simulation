# 코드 규칙

예약 서버(루트 모듈)의 이름, 전달 객체, 실패 처리, 주석, 포맷 기준이다. 패키지 구조와 트랜잭션 경계는 [아키텍처](architecture.md)에, 테스트 기준은 [테스트 안내](../testing/testing.md)에 있다.

## 1. 이름과 파일

- 식별자는 영어, 주석과 문서는 한국어로 쓴다. 업무 용어와 상태 이름은 [명세](../spec/reservation-core.md)의 것을 그대로 쓴다(`Hold`, `PaymentAttempt`, `ACTIVE`, `PAYING`, `UNKNOWN` 등).
- 클래스 이름은 기능 이름과 역할을 붙인다.
  - 변경과 조회의 진입: `HoldCommandService`, `HoldQueryService`
  - 트랜잭션 경계: `HoldCommandTransactions`, `HoldQueryTransactions`
  - 전이 판정: `HoldTransitionPolicy`, `PaymentTransitionPolicy`
  - 주기 작업: `HoldExpirationJob`(직접 실행 진입점), `HoldExpirationScheduler`(자동 실행)
  - 외부 연동: `PaymentGateway`와 구현 `FakePaymentGateway`, `HttpPaymentGateway`
- 메서드 이름은 동작을 드러낸다. 컨트롤러와 서비스는 `createHold`, `cancelHold`, `getHold`, `getSeats`, `startPayment`처럼 쓴다.
- 주요 타입, 공유 enum, 요청·응답 DTO는 타입 이름과 같은 파일에 하나씩 둔다. sealed 결과의 하위 타입과 그 결과에만 쓰는 거절 사유 enum(`HoldCreation`과 `HoldRejection`), private 보조 타입은 같은 파일에 둘 수 있다.
- 역할을 알 수 없는 `util`, `helper`, `misc` 패키지는 만들지 않는다.

## 2. 클래스와 인터페이스

- 서비스, 트랜잭션, SQL을 직접 쓰는 저장소는 구체 클래스로 둔다.
- 인터페이스는 구현을 바꿔 끼우거나 외부 계약을 표현할 때만 둔다. 지금은 `PaymentGateway`(가짜 구현과 HTTP 구현), `SuspendingPaymentGateway`(coroutine 호출), Spring Data 저장소뿐이다.
- 전이 정책은 DB와 Spring 없이 동작하는 순수 함수다. 입력은 `*Snapshot`과 `*Event`, 출력은 sealed `*TransitionDecision`이다.
- JPA 엔티티는 data class로 만들지 않는다. 값 객체와 DTO는 data class로 둔다.
- `val`을 우선한다. `!!`는 저장 뒤 id처럼 null이 아님이 확실한 곳에서만 쓴다.

## 3. 전달 객체와 변환

선점 생성 요청 하나를 따라가면 다음과 같다.

```text
HTTP 본문 → CreateHoldRequest → CreateHoldCommand → HoldCommandService
                (controller)        (toCommand)
DB → Hold(엔티티) → HoldResult → HoldCreation → HoldResponse 또는 ErrorResponse → HTTP
       (transaction에서 toResult)              (controller에서 toResponseEntity)
```

- `dto/request`, `dto/response`: HTTP 입력과 출력이다. 컨트롤러 밖으로 나가지 않는다.
- `dto/command`: 서비스 입력이다. 매개변수가 셋 이상이면 Command로 묶는다(`CreateHoldCommand`, `StartPaymentCommand`). 하나나 둘이면 그대로 넘긴다(`cancelHold(userId, holdId)`).
- `dto/result`: 서비스와 트랜잭션의 결과다. 엔티티는 `transaction` 패키지 안에서 `toResult()`로 바뀌어 나가며, 컨트롤러와 서비스에는 엔티티가 보이지 않는다.
- `*Transactions`의 메서드는 Command를 받지 않고 값을 하나씩 받는다. 서비스가 검증하고 계산한 값(좌석 id 목록, 금액 등)을 넘기는 내부 메서드이기 때문이다.
- 변환 위치는 크기에 따라 정한다. 한 파일에서만 쓰는 짧은 변환은 그 파일의 private 함수로 두고(`TrainController`), 여러 경우를 다루는 응답 변환은 `*Mapping.kt`로 분리한다(`HoldMapping`, `PaymentMapping`).
- 쓰지 않는 DTO는 만들지 않는다.

## 4. 실패 처리

- 예상할 수 있는 업무 결과는 sealed 결과 타입으로 돌려준다. 성공, 재전송, 거절, 미확정을 각각 하위 타입으로 둔다(`HoldCreation.Created`, `Existing`, `Rejected`, `PaymentOutcome.Checking` 등).
- sealed 타입과 enum을 다루는 `when`에는 `else`를 두지 않는다. 경우가 늘면 컴파일러가 빠진 곳을 알려 준다.
- 쓰기 트랜잭션 안에서 거절할 때는 예외를 던지지 않고 롤백만 표시한 뒤 `Rejected`를 돌려준다(`HoldCommandTransactions.rejectAndRollback`). 이미 넣은 선점과 좌석 연결이 커밋되지 않게 하기 위해서다. 이 방식은 그 트랜잭션이 가장 바깥일 때만 쓴다.
- DB 장애, 내부 불변 조건 위반, 있어야 할 행이 없는 경우는 예외로 둔다. 예상하지 못한 예외를 업무 거절로 바꾸지 않는다. 예외로 처리하는 업무 경우는 요청 키 고유 제약 위반 하나이고, 제약 이름으로 가려낸다(`HoldCommandService.isRequestKeyViolation`).
- HTTP로 바꿀 때만 응답 코드를 정한다. 소유자 아님과 대상 없음은 결과 타입에서는 다르지만 HTTP에서는 같은 404와 같은 사유 코드로 합친다(명세 16절).
- 헤더 검사는 `common.web`의 `withHeaders`와 `headerRejection`이 맡는다. 선점 요청 본문을 읽지 못한 경우는 선점 기능의 `HoldRequestBodyAdvice`가 `INVALID_SEATS`로 바꾼다.

## 5. 주석

- 주석에는 이유만 적는다. 코드가 무엇을 하는지 되풀이하지 않는다.
- 명세나 ADR에서 온 규칙은 번호를 붙여 근거를 남긴다(예: `// 명세 8절: 선점 행을 먼저 잠근다`).
- 남길 것: 락과 문장 순서의 이유, 트랜잭션 전파 속성을 고른 이유, 실험에서 확인한 한계.
- 덜어낼 것: 작업 이력, 단계 번호, 명세 문단의 긴 복사.
- 모든 메서드에 KDoc을 달지 않는다.
- 스코프 함수 중첩, 연산자 오버로딩, DSL, 인라인 함수는 필요할 때만 쓰고 이유를 한 줄 적는다.

## 6. 포맷

- 포맷 기준은 저장소 루트의 `.editorconfig`이고, ktlint 1.8.0(`intellij_idea` 스타일)로 검사한다. `./gradlew build`와 `check`에 검사가 포함되어 위반이 있으면 실패한다.
- 고칠 때는 `./gradlew :ktlintFormat`을 명시적으로 실행한다.
- 들여쓰기는 공백 4칸, 줄 길이 상한은 120자다. 테스트의 백틱 이름은 명세 문장을 담기 때문에 줄 길이 검사에서 뺀다.
- 여러 줄에 걸친 선언과 호출에는 trailing comma를 붙인다.
- wildcard import는 쓰지 않는다.
