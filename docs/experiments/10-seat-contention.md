# 실험 10. 좌석 경합과 락 대기

2차 · 좌석 버전(13단계, main). 1차(수량 버전)의 실험 2~9와 조건이 다르다.

- 상태: 실험 완료
- 날짜: 2026-12-09
- 기준: [ADR 0013](../adr/0013-seat-assignment.md) "확인하지 못한 것", [13-4b 작업 지시](../adr/13-4b-work-instruction.md), [명세](../spec/reservation-core.md) 8절 "락을 얻는 순서", 12절 "선점 경합"

1~5절은 실행 전에 정한 값이다. 실행 중에 바꾸지 않는다. 바꿔야 하면 멈추고 이 문서를 먼저 고친다. 6~7절은 실행하면서 채운다.

## 1. 질문

좌석 확보는 실행으로 확인하지 않은 가정 둘 위에 있다. 이 실험은 둘을 시험한다.

- 가정 1: 좌석 연결을 좌석 id 순으로 한 문장에 넣으면 잠금 순서가 정해져 교착이 생기지 않는다.
- 가정 2: `ON CONFLICT DO NOTHING`은 같은 좌석에 활성 연결을 넣고 아직 끝나지 않은 트랜잭션을 기다린다. 그 트랜잭션이 커밋하면 건너뛰고, 롤백하면 넣는다.

가정 1은 "이 조건에서 교착이 관측되지 않았다"까지만 답할 수 있다. 교착이 없음을 증명하지 않는다.

## 2. 환경

실험 2와 같다.

- CPU 32코어, Docker 메모리 32GB
- DB: PostgreSQL 18 (Testcontainers, `postgres:18`), 컨테이너 재사용 없음
- 격리 수준: READ COMMITTED
- 커넥션 풀: HikariCP, 최대 10(`application.yaml`)
- 기준 커밋: `72ae2b6`(13-4a). main 코드는 바꾸지 않는다.

## 3. 상황과 설정

상황마다 설정은 하나다. 반복마다 전용 열차와 사용자를 새로 만든다. 사례마다 열차는 10석(A1~A10), 1인 한도 4석이다.

| 사례 | 명세 12절 선점 경합 | 동시 요청 | 기대 결과 |
|---|---|---|---|
| C1 같은 좌석 | 1행 | 서로 다른 사용자 8명이 `[A1]` | `Created` 1, `SEAT_TAKEN` 7, 선점 1, A1의 활성 연결 1행(승자 소유), 잔여 9 |
| C2 겹치는 집합 | 2행 | 갑 `[A1, A2]`, 을 `[A2, A3]` (2건) | `Created` 1, `SEAT_TAKEN` 1, 패자 선점 0, 열차의 연결 = 승자 2행, 잔여 8, 제3자가 패자 쪽 좌석을 잡음 |
| C3 다른 순서 | 3행 | 갑 `[A1, A2]`, 을 `[A2, A1]` (2건) | `Created` 1, `SEAT_TAKEN` 1, 패자 선점 0, A1·A2 활성 연결은 승자 것, 잔여 8 |
| C4 고리 | 4행 | 사용자 i가 `[A(i), A(i+1), A(i+2)]` (10건, 10을 넘으면 1로) | 2 ≤ s ≤ 3, 패자마다 승자와 겹침, 선점 s, 연결 3s, 좌석마다 활성 최대 1, 잔여 10 − 3s |
| C5 생성과 취소 | 6행 | 갑의 `[A1]` 취소 1건과 다른 사용자 7명의 `[A1]` (8건) | 취소 성공, 갑의 연결 비활성, `Created` 0~1, 나머지 `SEAT_TAKEN`, 활성 연결 소유자 = 응답 |
| L1 락 대기 | 7행 | 순서 통제(아래) | 커밋 → `SEAT_TAKEN`, 롤백 → `Created` |

- 모든 사례에서 워커의 예외는 0건이어야 한다. 결과는 `Created`, `Rejected(사유)`, `40P01` 교착, 그 밖의 예외(클래스와 SQLState)로 나눠 센다. 서비스를 직접 부르므로 HTTP 500을 실측한 것이 아니다.
- C4의 사용자 9는 `[A9, A10, A1]`, 사용자 10은 `[A10, A1, A2]`를 그 순서대로 보낸다.
- C5의 `Created` 건수는 기록만 한다. 성공한 요청이 취소의 커밋 전에 이미 기다렸는지는 이 사례로 판정할 수 없다.
- L1: 테스트 연결(holder)이 다른 사용자의 선점과 A1의 활성 연결을 넣고 커밋하지 않는다. 워커를 띄우기 전에 대기 후보가 0건인지 본다. 워커가 `[A1]`을 요청한다. 관측 연결에서 워커가 holder에 막혀(`pg_blocking_pids`), `wait_event_type = 'Lock'`으로, `insert into hold_seat`를 실행 중인 것을 본 뒤 holder를 커밋(L1-커밋) 또는 롤백(L1-롤백)한다. 관측 제한 시간 10초.
- L1이 확인하는 범위는 다른 트랜잭션이 같은 좌석에 활성 연결을 넣고 미커밋인 경우다. 취소가 연결을 비활성화하는 동안의 대기는 시험하지 않는다.

## 4. 반복과 판정

- C1~C5는 20회 반복한다(`@RepeatedTest(20)`). L1은 각 1회다.
- 보호 장치를 넣은 구현(지금 구현)은 C1~C5 20회와 L1 둘이 모두 통과해야 하고, 예외와 교착이 0건이어야 한다. 어느 사례에서든 교착이 나오면 사례와 SQLState를 보존하고 멈춘다.
- 보호 장치를 뺀 변형은 판정 대상 사례에서 20회 중 10회 이상 실패해야 "테스트가 문제를 잡는다"고 인정한다. 못 미치면 테스트를 바꾸지 않고 관측 결과를 적는다. L1에는 이 기준을 적용하지 않는다.
- 독립 실행: 변형마다 사례 하나씩 Gradle을 따로 실행한다(`./gradlew :test --rerun --tests ...`). 새 JVM과 새 PostgreSQL 컨테이너라 다른 사례가 남긴 데이터가 없다. 결과 XML에 그 사례만 있는지 확인한다.
- 실패 횟수는 그 반복의 응답·열차·사용자에 대한 단언이 깨진 반복 수다. 이전 반복의 데이터로 공용 검사만 실패한 반복은 따로 센다. 1회차의 공용 검사 결과는 따로 적는다.
- 변형 3에서 `40P01`이 한 번이라도 나오면 그 사례에서 교착은 관측된 것이다. 실패가 1~9회면 관측 횟수와 검출 기준 미달을 함께 적는다.
- 처리 시간은 단언하지 않는다. 20회 반복이 빌드에 더하는 시간을 6절에 적는다.

## 5. 보호 장치와 빼는 방법

| 변형 | 보호 장치 | 빼는 방법 | 판정 대상(●)과 관측(○) |
|---|---|---|---|
| 1 이중 점유 | 부분 고유 인덱스 `hold_seat_active_seat_key`와 `ON CONFLICT` | 임시 `V5__drop_active_seat_key.sql`로 인덱스를 지우고, 좌석 연결 삽입을 "좌석 id 오름차순으로 활성 연결 조회 → 없으면 `ON CONFLICT` 없이 삽입"으로 바꾼다 | ● C1~C4, ○ C5, L1 둘 |
| 2 패자의 흔적 | 점유 거절의 롤백 표시 | 행 수 부족일 때 롤백 표시 없이 `Rejected(SEAT_TAKEN)`을 돌려준다 | ● C2, C4, ○ C1, C3, C5, L1-커밋 |
| 3 삽입 순서 | 좌석 id 오름차순 한 문장 | 요청에 적힌 순서대로 한 행씩 `ON CONFLICT DO NOTHING`으로 넣는다 | ● C3, C4 |

- 변형은 작업 트리에서 하나씩 적용하고 되돌린다. 커밋하지 않는다. 되돌린 뒤 `git status`와 `git diff`를 확인한다. 실험 2·3은 기준 커밋에서 만든 임시 브랜치에서 했지만, 13단계는 브랜치를 두지 않으므로 작업 트리에서 한다.
- 변형 1의 C4는 좌석별 활성 연결 수로 판정한다. 잔여 수 등식(10 − 3s)은 중복 행이 있어도 성립할 수 있어 독립 근거가 아니다.
- 변형 1의 L1은 holder를 끝내기 전에 워커가 정상 완료했는지와 그 결과를 적는다. 10초 제한 시간이 지난 것만으로 "대기 없이 삽입했다"고 적지 않는다.

## 6. 결과

2026-12-09 실행. 모든 실행은 `72ae2b6` 위의 작업 트리(13-4b 테스트 추가, main 코드 변경 없음)에서 사례마다 Gradle을 따로 띄웠다.

### 지금 구현

| 사례 | 실패 | 예외·교착 | 비고 |
|---|---|---|---|
| C1 | 0/20 | 0 | |
| C2 | 0/20 | 0 | |
| C3 | 0/20 | 0 | |
| C4 | 0/20 | 0 | |
| C5 | 0/20 | 0 | `Created` 0건 1회, 1건 19회 |
| L1-커밋 | 통과 | 0 | |
| L1-롤백 | 통과 | 0 | |

- 전체 빌드(`./gradlew build`)에서도 C1~C5와 L1이 모두 통과했다. 그때 C5의 `Created`도 0건 1회, 1건 19회였다.
- C5의 성공은 "취소가 커밋된 뒤 그 좌석을 잡았다"까지만 뜻한다. 성공한 요청이 취소의 커밋 전에 이미 기다리고 있었는지는 이 사례로 판정할 수 없다.

### L1의 관측

- 두 테스트 모두 holder가 열린 동안 같은 워커 연결에서 아래가 관측됐다. holder의 PID가 `pg_blocking_pids`에 있었고, `state = active`, `wait_event_type = Lock`이었다. 기다리는 문장은 `insert into hold_seat (hold_id, seat_id, active) …`였다.
- `wait_event`는 두 테스트 모두 `transactionid`였다. 일회용 코드로 한 번 읽고 지웠다.
- SQL 로그(JdbcTemplate TRACE)에서 본 워커의 쓰기 트랜잭션:
  - L1-커밋: `insert into hold_seat … order by s.id on conflict (seat_id) where active do nothing` → `SQL update affected 0 rows` → `Transactional code has requested rollback` → 롤백
  - L1-롤백: 같은 문장 → `SQL update affected 1 rows` → 커밋
- 이 결과의 범위는 다른 트랜잭션이 같은 좌석에 활성 연결을 넣고 커밋하지 않은 경우다. 취소가 연결을 비활성화하는 동안의 대기는 시험하지 않았다.

### 변형 1. 이중 점유

자기 단언 실패 / 공용 검사에서만 실패한 반복 / 20회:

| 사례 | 자기 단언 | 공용 검사만 | 1회차 공용 검사 |
|---|---|---|---|
| C1 ● | 20 | 0 | I1 (나) 위반 |
| C2 ● | 20 | 0 | I1 (나) 위반 |
| C3 ● | 20 | 0 | I1 (나) 위반 |
| C4 ● | 20 | 0 | I1 (나) 위반 |
| C5 ○ | 19 | 0 | 통과(1회차는 `Created` 0건) |

- C1: 첫 실패는 "`Created` 1건". 19회 `{Created=8}`, 1회 `{Created=7, Rejected(SEAT_TAKEN)=1}`.
- C2, C3: 첫 실패는 "`Created` 1건". 20회 모두 `{Created=2}`.
- C4: 첫 실패는 "좌석마다 활성 연결 최대 하나". 20회 모두 `{Created=10}`이었고, A1~A10의 활성 연결이 모두 둘 이상이었다.
- C5: 18회 `{Created=7}`, 1회 `{Created=6, Rejected(SEAT_TAKEN)=1}`, 취소는 모두 `Cancelled`. 1회차는 `Created` 0건으로 통과했다.
- L1(○) 두 테스트 모두 관측 단계에서 실패했다(10초 동안 후보 0개). 두 테스트 모두 holder를 끝내기 전에 워커가 정상 완료했고, 결과는 `Created(seats=[A1])`이었다. 대기 없이 삽입한 근거는 이 완료 결과다.

diff(되돌림):

```diff
+++ src/main/resources/db/migration/V5__drop_active_seat_key.sql (임시 파일)
+drop index hold_seat_active_seat_key;
--- src/main/kotlin/com/example/trainreservation/hold/SeatHoldCreator.kt
-		val inserted = jdbc.update(INSERT_LINKS, mapOf("holdId" to hold.id!!, "seatIds" to seatIds))
+		var inserted = 0
+		for (seatId in seatIds.sorted()) {
+			val taken = jdbc.queryForObject("select count(*) from hold_seat where seat_id = :seatId and active", mapOf("seatId" to seatId), Int::class.java)!!
+			if (taken == 0) inserted += jdbc.update("insert into hold_seat (hold_id, seat_id, active) values (:holdId, :seatId, true)", mapOf("holdId" to hold.id!!, "seatId" to seatId))
+		}
```

### 변형 2. 패자의 흔적

| 사례 | 자기 단언 | 공용 검사만 | 1회차 공용 검사 |
|---|---|---|---|
| C1 ○ | 20 | 0 | I1 (다) 위반 |
| C2 ● | 20 | 0 | I1 (다) 위반 |
| C3 ○ | 20 | 0 | I1 (다) 위반 |
| C4 ● | 20 | 0 | I1 (다) 위반 |
| C5 ○ | 20 | 0 | I1 (다) 위반 |

- C1~C3은 응답만으로 변형을 구분할 수 있었던 사례가 없었고, C4에서는 패자의 활성 연결이 남아 성공이 1건에 그친 반복도 있었다.
- C1: "그 열차의 선점 1건"이 깨졌다(8건). 패자 7명의 빈 선점이 남았다.
- C2, C3: "패자의 사용자·열차·요청 키로 찾은 `hold` 0건"이 깨졌다(1건).
- C4: 패자가 넣은 일부 좌석이 활성으로 남았다. 첫 실패는 11회가 "패자가 어느 승자와도 겹치지 않는다", 8회가 "그 열차의 선점 수 = s"(실제 10건, 패자의 선점이 모두 남음), 1회가 "성공 건수 2~3"(`{Created=1, Rejected(SEAT_TAKEN)=9}`)이었다. 패자의 연결이 남아 다른 요청을 거절시켰으므로, 승자와 겹치지 않는 패자가 생겼다.
- C5: "그 열차의 선점 1 + `Created` 건수"가 깨졌다(8건).
- L1-커밋(○): "을의 선점이 없다"가 깨졌다(1건).
- L1-롤백: 자기 단언은 통과하고 공용 검사만 실패했다(I1 (다): hold 2). 같은 JVM에서 먼저 돈 L1-커밋이 남긴 을의 빈 선점이다. 이 변형의 대상이 아니다.

diff(되돌림):

```diff
-		if (inserted != seatIds.size) return rejectAndRollback(HoldRejection.SEAT_TAKEN)
+		if (inserted != seatIds.size) return HoldCreation.Rejected(HoldRejection.SEAT_TAKEN)
```

### 변형 3. 삽입 순서

| 사례 | 자기 단언 | 공용 검사만 | `40P01`이 나온 반복 | 1회차 공용 검사 |
|---|---|---|---|---|
| C3 ● | 19 | 0 | 19 | 통과 |
| C4 ● | 20 | 0 | 20 | 통과 |

- C3: 19회 `{Created=1, 교착 PessimisticLockingFailureException[40P01]=1}`. 10회차만 교착 없이 통과했다.
- C4: 20회 모두 `{Created=3, Rejected(SEAT_TAKEN)=5, 교착 PessimisticLockingFailureException[40P01]=2}`.
- 두 사례 모두 첫 실패는 "예외 0건"이다. DB의 값은 공용 검사를 통과했다. 교착으로 끝난 요청은 롤백됐다.
- 교착 예외 원문(C3 1회차): `ERROR: deadlock detected … Process 82 waits for ShareLock on transaction 766; blocked by process 83. Process 83 waits for ShareLock on transaction 765; blocked by process 82. … while inserting index tuple (0,1) in relation "hold_seat"`
- Spring이 번역한 예외 클래스는 `PessimisticLockingFailureException`이었다. 서비스를 직접 부른 결과이고, HTTP 응답은 실측하지 않았다.
- 교착 검출을 기다리느라 실행 시간이 길었다(C3 27초, C4 49초. 다른 실행은 약 8초).

diff(되돌림). 좌석 번호에서 id로 바꾸는 일은 삽입 문장 안에서 열차·호차·번호로 했다. 읽기 단계의 좌석 행에는 번호가 없어서다:

```diff
-		val inserted = jdbc.update(INSERT_LINKS, mapOf("holdId" to hold.id!!, "seatIds" to seatIds))
+		var inserted = 0
+		for (seat in seats) {
+			inserted += jdbc.update(
+				"insert into hold_seat (hold_id, seat_id, active) select :holdId, s.id, true from seat s where s.train_id = :trainId and s.car = :car and s.no = :no on conflict (seat_id) where active do nothing",
+				mapOf("holdId" to hold.id!!, "trainId" to trainId, "car" to seat.car.toString(), "no" to seat.no),
+			)
+		}
```

### 되돌린 뒤

- 변형마다 `SeatHoldCreator.kt`를 적용 전 사본으로 되돌렸다. 그 뒤 `git diff --stat -- src/main`은 비어 있었다.
- 변형 1의 `V5`는 작업 트리에서 지웠다. `:processResources`를 다시 돌린 뒤 `build/resources/main/db/migration`에도 없다(V1~V4만 있다).

### 빌드 시간

| 항목 | 값 |
|---|---|
| `./gradlew build` 전체 | 56초 |
| 새 테스트 102개의 실행 시간 합(결과 XML) | 3.8초 |

## 7. 해석과 후속

- 가정 2: 같은 좌석에 다른 트랜잭션이 활성 연결을 넣고 커밋하지 않은 동안, `ON CONFLICT DO NOTHING` 삽입은 그 트랜잭션의 끝을 기다렸다(`Lock`/`transactionid`). 그 트랜잭션이 커밋하면 건너뛰었고(0행, `SEAT_TAKEN`), 롤백하면 넣었다(1행, 성공). 취소가 연결을 비활성화하는 동안의 대기는 시험하지 않았다.
- 가정 1: 지금 구현(좌석 id 오름차순 한 문장)에서 사례별 독립 실행에서 C1~C5 합계 100회, 전체 빌드 한 번에서 같은 사례 합계 100회 동안 교착이 관측되지 않았다. 요청 순서대로 한 행씩 넣는 변형에서는 C3 19/20, C4 20/20에서 `40P01`이 관측됐다. 변형은 좌석 순서와 삽입 문장의 수를 함께 바꿨으므로 좌석 순서만의 효과는 분리하지 않았다. 교착이 없음을 증명하지는 않는다.
- 이중 점유(변형 1)와 패자의 흔적(변형 2)은 판정 대상 사례에서 모두 20/20으로 잡혔다. 1회차 공용 검사도 각각 I1 (나), I1 (다)로 잡았다.
- C5의 성공 분포는 1건이 19회였다. 두 결과(`SEAT_TAKEN`만, 1건 성공)가 모두 관측됐다. 성공한 요청이 취소를 기다렸는지는 판정하지 않는다.
- 후속: 명세 8절의 세 문장을 이 결과에 맞춰 고쳤다(13-4b, 승인된 문구).
