# 13-8 작업 지시 · 관측(실험 11)

- 상태: 완료(2026-12-10). 커밋 1 구현, 반복 수 보정(안 C) 커밋, 결과 커밋
- 날짜: 2026-12-10
- 기준 커밋: `e2df8db`(13-7)
- 기준 문서
  - [ADR 0013](0013-seat-assignment.md): 결정 10(34행)·13, "관측과 그 해석"(104~113행), 완료 기준 177행
  - 13단계 계획 7판: 4절 "관측(13-8)"(353~368행), 6절의 13-8 줄(407행), 표 아래 411행, 449행, 확인 항목 4·5·6(487~489행)
  - 로드맵 13단계의 13-8 줄

## 목적

ADR 0013 완료 기준 177행을 채운다: "두 패턴의 관측 기록과 실행 뒤 불변 조건 위반 건수가 실험 문서(실험 11)에 있다."

- 두 패턴은 좌석 고르는 범위만 다르다. 하나는 전체 1,000석, 하나는 한 호차 50석이다. 스크립트가 좌석 조회로 빈자리를 보고, 그중에서 무작위로 골라 선점을 요청한다.
- 관측은 후속 조사 대상을 찾는 데 쓴다. Redis 도입 효과, 교착이 없다는 것, 처리 성능은 입증하지 않는다(ADR 112행).

## 이 단계의 순서

로드맵 13-8 줄의 순서를 따른다.

1. 조건 확정: 이 작업 지시의 2절 값을 판정받는다. 승인되면 실험 11 문서의 1~5절에 고정한다.
2. 스크립트 수정: 4절. Claude Code의 확인은 5절 판정 5대로 한다.
3. 커밋 1: 조건, 스크립트, 이 작업 지시
4. 소유자 실행(커밋 1에서): 첫 준비(2.3), 부하 전 SQL 확인(8.2), 짧은 시험, 관측 한 번
5. 커밋 2: 실험 11 문서의 6~7절, 완료 판정, 로드맵

이 작업 지시는 2026-12-10에 승인됐다. 커밋 1은 1~3번이다. 4번은 소유자가 커밋 1에서 하고, 5번은 실제 출력을 검토한 뒤 커밋 2에 담는다.

### 승인 판정 반영 기록(2026-12-10)

승인과 함께 실행 판정을 아래처럼 통일했다. 실험 11 문서와 스크립트, 이 문서의 7~9절에 반영했다.

1. **DB 이름 거절 시험**: 관리용 `postgres` DB에 `PGOPTIONS='-c default_transaction_read_only=on'`으로 연결해 실제 `reset.sql`을 넣는다.
   - 통과 증거는 둘이다: 종료 코드 비정상, `reset.sql` 고유의 DB 이름 불일치 문구
   - 테이블 부재나 읽기 전용 위반으로 실패하면 이름 확인이 작동했다는 증거가 아니다.
   - 9절에서 이 시험의 예상 실패와 `seat_obs`에서의 SQL 실패를 나눴다.
2. **불변 조건과 집계는 `invariants.sql` 한 파일**: 불변 조건 질의 뒤 `invariants-done`, 집계 뒤 마지막 줄 `tally-done`
   - 호출 측은 종료 코드 0과 두 표식의 순서를 모두 확인한다.
   - `run-all.sh`는 `tee`를 쓰지 않고 파일로 바로 보낸다. 손으로 `tee`를 쓸 때는 `${PIPESTATUS[0]}`을 본다.
   - `reset.sql`은 따로 커밋 성공(`reset-done`)과 초기 좌석 수를 확인한다.
3. **예정 횟수의 기준**: `short`는 패턴당 20회, `observe`는 패턴당 400회로 검사한다.
   - 요약 수집이 실패하면 누락 지표를 0으로 채우지 않는다.
   - 충돌이나 빈자리 부족이 실제 0건이면 유효한 결과다. 그 응답시간과 관측 시각은 "표본 없음"으로 남긴다.
4. **완료 판정에 9절의 중단 조건을 적용**: 두 대조식이 맞아도 아래가 있으면 원자료를 보존하고 판정을 요청한다.
   - `hold_unexpected` > 0
   - `hold_201`이 DB 커밋 수보다 많음
   - 매진 관측과 DB 상태의 불일치
   - 모든 조회가 실패해 좌석 선택 자체를 관측하지 못한 실행

### 반복 수 보정 판정 반영 기록(2026-12-10, 안 C)

`9aab663`의 짧은 시험과 관측이 두 패턴 모두 "실제 시작 = 예정" 하나로 조건 미달이었다(실험 11 문서 3.5). 판정은 안 C다.

- `9aab663`의 원자료와 당시의 "조건 미달" 판정은 보존한다. 예정 + 1번째 시작이 종료 경계에서 생겼다는 설명은 추론으로 기록한다.
- k6가 시작한 반복 수와 실제 좌석 선택 시작 수를 나눈다. `iterationInTest` ≥ 예정 횟수인 반복은 조회 전에 끝내고 `over_skipped`로 센다.
- 요약에서 `iter_started` = `select_started` + `over_skipped`(대조식 0)를 대조한다. 기존 첫 대조식의 왼쪽은 `select_started`다. 선점 결과 대조식과 누락·중단 0 조건은 그대로다.
- 비교 성립 조건의 첫 항목은 `select_started` = 예정이다.
- 예열에도 같은 상한을 적용한다. 예열 결과는 참고용이다.
- 속도, 길이, 요청당 좌석 수, 선택 범위는 그대로다.
- 보정은 재실행 전에 별도 로컬 커밋으로 남긴다. 소유자가 그 커밋에서 `short`를 돌려 두 패턴 모두 `select_started=20`과 나머지 조건 통과를 확인한 뒤 `observe`로 간다. `short`가 조건 미달이면 그 단계에서 멈춘다.
- 결과 커밋과 13-8 완료는 본 실행의 두 패턴 각 400회와 DB·불변 조건 결과를 검토한 뒤 판정한다.

### 판정 반영 기록

1판에 대한 검토 판정(2026-12-10)을 반영했다.

- 판정 1~4: 2절 값, `run-all.sh` 재작성, `CommitLossRelay.java` 삭제, 커밋 둘을 채택했다.
  - 50회/초에서의 경합 정도는 추론으로 둔다.
  - 충돌이 0건이어도 다른 유효성 조건을 채우면 관측 결과로 기록한다.
- 판정 5: 임시 컨테이너 `obs-sqlcheck` 절차를 뺐다.
  - Claude Code는 `bash -n`, SQL·JS 정적 대조, 변경 범위 확인을 맡는다.
  - 실제 SQL 확인, 짧은 시험, 본 실행은 소유자가 `perf-pg` 안의 `seat_obs`에서 한다.
- 승인 전 수정 사항
  - 예정 횟수와 실제 시작 횟수를 따로 적고 비교 성립 조건을 둔다(2.5, 3.1).
  - 사용자와 요청 키에 실행 구분과 `exec.scenario.iterationInTest`를 넣는다(2.1).
  - `gracefulStop` 안에 모든 반복이 끝난다고 가정하지 않는다(2.1, 2.5).
  - 매진 판정의 기준은 열차 1에 커밋된 선점 수다. 시각은 클라이언트 관측 시각으로 적는다(3.1, 3.2).
  - 빈 DB의 첫 실행 순서를 2.3 한 곳에 정했다.
  - `reset.sql`은 한 트랜잭션으로 묶는다. 두 SQL 파일에 `ON_ERROR_STOP`을 두고 호출 측이 종료 코드를 확인한다(4절).
  - SQL 오류로 출력이 빈 경우를 위반 0으로 세지 않는다(3.2, 7절).
  - 조회 조건과 난수 문장을 정정했다(2.1, 2.2).
  - `run-all.sh`의 새 호출 형식과 옛 인자 거절을 명시했다(4절).
- 위 내용을 완료 기준(7절), 검증 명령(8절), 중단 조건(9절)에도 넣었다.

## 1. 지금 상태 `[확인]`

- `perf/`의 스크립트는 모두 수량 방식(실험 5~7)용이다. main의 스키마와 맞지 않는다(계획 411행).
  - `reset.sql`은 `train.available_seats`에 값을 넣는다. 이 열은 `V5`가 지웠다. `hold.amount`, `seat`, `hold_seat`도 넣지 않는다.
  - `invariants.sql`의 I1은 `available_seats`로 계산한다. 좌석 연결 조건(I1 (가)~(마))과 I10이 없다.
  - `hold-creation.js`는 `{"seats":1}`(수량)을 보낸다. 좌석 방식에서는 `INVALID_SEATS`로 거절된다.
  - `run-all.sh`(1,142행)는 실험 7의 비교 측정용이다.
    - 호출 형식: `bash perf/run-all.sh <pessimistic-lock|conditional-update|redis> [short|rig-check]`(38행)
    - 방식 인자 셋, 천장, 목표 장면 3번, 처음부터 매진, 표본용 실행, 측정용 Redis, 시계 감시를 담고 있다.
    - `--reservation.hold-creation=$METHOD`를 넘기지만 이 설정은 13-2에서 사라졌다(`src/main`에 `hold-creation`이 없다).
    - `perf-pg`가 없으면 `docker run`으로 만든다.
- 측정 장치: `perf-pg` 컨테이너(`postgres:18`, `127.0.0.1:15432`, 볼륨 `perf-pg-data`)와 그 안의 `perf` DB(수량 버전, 보존 대상, 결정 10). Windows의 k6 v2.4.0(ADR 0009).
- 서버 쪽 값: `application.yaml`에 따르면 아래와 같다.
  - 선점 유지 5분, 1인 한도 4석, HikariCP 최대 10
  - 만료·복구 작업은 켜져 있다. 관측에서는 시작 인자로 끈다(지금 `run-all.sh`와 같음).
  - 결제 구현은 `fake`다. 관측은 결제하지 않는다.
- API
  - 좌석 조회: `GET /trains/{id}/seats`. 본문은 `trainId`와 `seats[seat, grade, price, status]`이고, 요청마다 그 열차의 좌석 전부(1,000개)를 준다. 호차를 거르는 매개변수는 없다.
  - 선점: `POST /trains/{id}/holds`. 본문은 `{"seats":["A1","A2"]}`, 헤더는 `X-User-Id`와 `Idempotency-Key`다. 거절 본문은 `{"code":"SEAT_TAKEN"}` 꼴이다(`ErrorBody`).
  - `user_id`와 `request_key`는 `varchar(100)`이다(`V1__init.sql` 11·15행).
- `mock_pg` 스키마는 예매 서버 DB 안에 있다(`V2__mock_pg.sql`). 그래서 공용 검사의 I8 질의를 새 DB에서도 그대로 돌릴 수 있다.
- k6 문서로 확인한 것(Context7, `grafana/k6-docs`의 `v2.4.x` 문서) `[확인]`
  - `k6/execution`의 `exec.scenario.iterationInTest`: 시나리오 안에서 반복마다 다른 번호다. 시나리오가 다르면 겹칠 수 있다.
  - `exec.scenario.startTime`: 시나리오 시작 시각. 경과 시간은 `new Date() - new Date(exec.scenario.startTime)`로 구한다.
  - `randomSeed(int)`: `Math.random`의 씨앗을 고정한다.
  - `gracefulStop`이 지나도 끝나지 않은 반복은 중단(interrupted)된다.
  - `dropped_iterations`: 도착률 실행기가 시작하지 못한 반복 수
  - 2판까지는 "latest" 문서로 확인했다. 커밋 1 구현 때 `v2.4.x` 문서에서 `startTime`의 쓰임(`new Date(exec.scenario.startTime)`), `iterationInTest`, "complete and N interrupted iterations" 출력, `dropped_iterations`를 다시 확인했다.
  - k6를 파일로 출력할 때(터미널이 아닐 때) interrupted 줄이 나오는지, 표본이 없는 Counter가 요약 자료에서 빠지는지는 짧은 시험에서 확인한다 `[미확인]`.

## 2. 실험 11에 사전 고정할 값

실험 11 문서 1~5절에 아래 값을 적는다. 실행 중에 바꾸지 않는다. 바꿔야 하면 멈추고 문서부터 고친다(실험 10과 같은 규칙). 값은 판정 1에서 채택됐다.

### 2.1 두 패턴에 같은 것

- **열차 상태**: 패턴마다 `reset.sql`로 같은 빈 상태를 만든다.
  - 열차 1(관측용): 1,000석, 활성 연결 0
  - 열차 2(예열용): 1,000석
  - `restart identity`라서 좌석 id도 두 패턴에서 같다.
- **요청당 좌석 수**: 2석
  - 근거: 계획과 ADR의 상한 예시가 2석이다(25건).
  - 1인 한도(4석) 안이라 한도 거절이 섞이지 않는다.
  - 한 호차에 남는 빈자리가 늘 짝수(50 − 2s)다. 그래서 빈자리 부족은 0석일 때만 생긴다.
- **사용자 수 = 좌석 선택 시작 예정 횟수**: 400
  - 예정 횟수(400)와 실제 시작 횟수를 따로 적는다(3.1).
  - 시작마다 다른 사용자와 요청 키를 쓴다.
    - 사용자: `<실행 구분>-u-<iterationInTest>`
    - 요청 키: `<실행 구분>-k-<iterationInTest>`
    - 실행 구분: `<결과 폴더 시각>-<패턴>-<warmup|main>`. 예열과 본 실행은 k6를 따로 실행하므로 `iterationInTest`가 둘 다 0부터 시작한다. 실행 구분이 그 겹침을 막는다.
    - `iterationInTest`는 가상 사용자 사이에서도 겹치지 않는다. 그래서 가상 사용자 번호를 이름에 넣지 않는다.
    - 길이는 100자 안이다.
  - 근거:
    - 한 사용자가 한 번만 고르므로 1인 한도와 같은 사용자의 권고 락이 결과에 끼지 않는다. 계획 4절이 좌석 경합 사례에 같은 사용자를 쓰지 않는 것과 같은 이유다.
    - 400 × 2 = 800석 < 1,000석이라 전체 패턴은 구조상 매진에 닿지 않는다. 전체 패턴의 빈자리 부족은 0이어야 하고, 한 호차 패턴과는 고르는 범위만 다르다.
- **시작 속도와 길이**: 초당 50회, 8초(k6 `constant-arrival-rate`, 예정 400회)
  - 근거 `[추론]`:
    - 경합은 한 사용자의 조회부터 선점 커밋까지의 구간에 다른 사용자의 조회가 끼어들 때 생긴다.
    - 그 구간이 수십 ms라면, 초당 20회에서는 한 호차가 매진되는 몇 초 동안 겹침이 드물다. 초당 50회면 시작마다 평균 1회 안팎이 겹친다.
    - 초당 100회 × 4초도 같은 400회지만, 실행이 너무 짧아 예열 뒤의 안정 구간이 거의 없다.
    - 구간 길이는 측정하지 않았다. 50회/초에서 실제로 얼마나 경합할지는 추론이다. 충돌이 0건이어도 2.5의 조건을 채우면 관측 결과로 기록한다.
- **실행 시간 5분 미만**: k6 실행 한 번은 시작 8초에 `gracefulStop` 90초를 더한 98초 안에 끝난다.
  - 이 시간 안에 모든 반복이 끝난다고 가정하지 않는다.
    - 조회와 선점에 각각 60초 타임아웃이 있다. 그래서 반복 하나가 최대 약 120초 걸릴 수 있고, 98초를 넘기면 k6가 그 반복을 중단한다.
    - 중단된 반복은 3.1에서 세고, 2.5의 비교 성립 조건에 넣는다.
  - 패턴 하나(예열과 본 실행, k6 두 번)는 196초 안이다. 애플리케이션 시작·종료는 이 시간에 넣지 않는다.
  - 반환이 없다는 전제는 둘이 받친다.
    - 선점 유지 5분보다 짧은 실행
    - 만료 작업을 끔(`--reservation.expiration.enabled=false`)
  - 관측 스크립트는 결제와 취소를 하지 않는다.
- **조회와 선점 사이**: 기다리지 않는다(생각 시간 0). 충돌 뒤 다시 고르지 않는다(재시도 없음).
- **무작위 선택**: 조회 본문에서 `status = AVAILABLE`이고 범위 안인 좌석을 모은다. 그 가운데 서로 다른 2석을 균등하게 고른다(부분 Fisher–Yates, `Math.random`).
  - 짝 좌석을 우선하지 않는다.
  - 씨앗은 고정하지 않는다(`randomSeed`를 부르지 않는다).
    - k6에는 `randomSeed()`가 있어 씨앗을 고정할 수 있다.
    - 고정하지 않는 이유 `[추론]`: 어느 반복이 어느 가상 사용자에서 돌지, 조회가 어떤 순서로 커밋을 보는지는 실행마다 다르다. 씨앗을 고정해도 같은 선택이 다시 나온다고 보기 어렵다.
    - 다시 실행하면 같은 선택이 나오지 않는다. 이것을 실험 11 문서의 한계에 적는다.
- **빈자리 부족**: 범위 안의 빈자리가 2석보다 적으면 선점을 요청하지 않고 "빈자리 부족"으로 센다. 충돌로 세지 않는다(ADR 107행).
- **예열**: 본 실행 직전에 열차 2에서 같은 값으로 돈다(전체 범위, 초당 50회, 8초, 예정 400회). 결과로 쓰지 않는다.
  - 두 패턴이 같은 예열을 거친다.
  - 열차 1은 빈 채로 남는다.
- **애플리케이션**: 패턴마다 새로 띄우고 끝나면 내린다.
  - 시작 인자: `--server.port=18080`, `seat_obs` 주소, `--spring.datasource.password=perf`, `--reservation.expiration.enabled=false`, `--reservation.recovery.enabled=false`
  - 나머지는 `application.yaml` 그대로다(HikariCP 10, Tomcat 기본값).
- **k6**: Windows 직접 실행, v2.4.0, 요청 타임아웃 60초, `gracefulStop` 90초
  - 가상 사용자: 미리 50, 최대 200

### 2.2 패턴마다 다른 것

- **전체 패턴**(`all`): 열차 1의 A~T 1,000석에서 고른다.
- **한 호차 패턴**(`car-A`): 열차 1의 A호차 50석(A1~A50, 특등)에서 고른다.
  - 근거: 등급은 경합과 무관하고, 계획·테스트의 예시 좌석이 A호차다.
- **조회 방식**: 두 패턴 모두 같은 API(`GET /trains/1/seats`)에서 1,000행을 받고, 범위는 스크립트가 거른다.
  - 맞춘 것은 조회 방식과 행 수다. 조회 응답시간이 두 패턴에서 같다고 보지 않는다.
  - 실제 조회 응답시간은 패턴마다 측정값으로 남긴다(3.1).
- **순서**: 전체 → 한 호차. 패턴 사이에 애플리케이션을 내리고 DB를 초기화하므로 순서의 영향은 작다고 본다 `[추론]`.

### 2.3 DB와 빈 DB의 첫 준비

- **이름**: `seat_obs`(`perf-pg` 안의 새 DB, 소유자 `perf`)
  - 근거: 11·12단계의 `kill_b`, `req_pg`처럼 용도를 이름에 둔다.
  - `perf`로 시작하지 않게 해서 보존 대상과 헷갈리지 않게 한다.
- **보존**: 새 컨테이너와 볼륨을 만들지 않는다. `perf` DB에는 연결하지 않는다. 연결 확인용 `pg_isready`만 예외다.
- **첫 준비**: 소유자가 한 번 한다. 순서는 이 절의 것 하나뿐이다. `run-all.sh`는 DB를 만들지 않는다.
  1. 관리용 `postgres` DB에 연결해 `seat_obs`가 있는지 본다.
  2. 없을 때만 `create database seat_obs owner perf`를 실행한다.
  3. 애플리케이션을 `seat_obs` 주소로 띄워 Flyway가 V1~V6을 적용하게 한다.
  4. `seat_obs`의 `flyway_schema_history`에서 V1~V6이 모두 `success = true`인지 본다.
  5. 애플리케이션을 내리고, 포트 18080이 비었는지와 `seat_obs`에 `train-reservation` 세션이 없는지 본다.
  6. 첫 `reset.sql`을 실행한다(종료 코드 0 확인).
  7. 부하를 주기 전 SQL 확인(8.2)을 한다.
- 명령은 실험 11 문서 4절에 적는다(8.2에 초안).
- `run-all.sh`는 시작할 때 `seat_obs`가 있는지와 V1~V6이 적용됐는지만 본다. 아니면 2.3을 하라는 문구를 내고 멈춘다.
- 실행 뒤 `seat_obs`는 지우지 않고 이름을 보고한다. 지우는 것은 소유자가 정한다.

### 2.4 패턴 하나의 순서(`run-all.sh`)

2.3을 마친 뒤의 순서다.

1. `seat_obs`에 `train-reservation` 세션이 없음을 확인
2. `reset.sql`(한 트랜잭션, 종료 코드 확인)
3. 애플리케이션 시작
4. 시작 뒤 확인
   - `GET /trains/1`, `/trains/2`의 `availableSeats`가 1000
   - `GET /trains/1/seats`의 `AVAILABLE`이 1,000개
   - 연결 이름 `train-reservation`의 세션이 있음
5. 예열(열차 2)
6. 본 실행(열차 1)
7. 처리 중인 요청 정리: `state <> 'idle'` 세션이 연속 3초 0
8. 애플리케이션 종료와 종료 확인: 프로세스 종료, 포트 18080 비움, `seat_obs`의 `train-reservation` 세션 0
9. `invariants.sql`과 집계 질의(종료 코드와 끝 표시 확인, 3.2)

### 2.5 비교 성립 조건

두 패턴 각각 본 실행이 아래를 모두 채워야 두 패턴을 비교하는 관측으로 쓴다.

- 좌석 선택 시작(`select_started`) = 예정(`observe` 400, `short` 20. 승인 판정 3, 보정 판정)
- `dropped_iterations` 0
- 중단된 반복 0
- 3.1의 세 대조식이 성립
- 요약 수집 성공(요약 파일, 마지막 줄 `summary-complete`, 지표 키 모두 있음)
- `invariants.sql`이 종료 코드 0이고 두 끝 표시가 순서대로 있음(3.2)

채우지 못한 실행은 원자료(요약, k6 출력, CSV, SQL 출력)를 지우지 않고 남긴다. 그 실행은 "조건 미달"로 보고하고, 두 패턴 비교에는 쓰지 않는다. 다시 실행할지는 판정을 받는다.

## 3. 기록할 것

### 3.1 k6가 세는 것(본 실행마다)

- **반복 수**
  - 예정 횟수: 400(속도 × 길이, 스크립트가 요약에 적음). 좌석 선택 시작의 상한
  - k6 반복 시작(`iter_started`): 반복 첫 줄에서 1 더함
  - 좌석 선택 시작(`select_started`): `iterationInTest` < 예정 횟수인 반복
  - 초과 생략(`over_skipped`): `iterationInTest` ≥ 예정 횟수인 반복. 조회 전에 끝남
  - 끝난 반복(`iter_finished`): 반복이 어느 갈래로든 끝나는 곳에서 1 더함
  - 중단된 반복 = `iter_started` − `iter_finished`. k6 끝 출력의 "interrupted iterations"도 함께 적는다.
  - `dropped_iterations`: k6 요약 값. 버려진 반복이 있을 때만 생기므로, 요약이 수집됐는데 값이 없으면 0이다. 요약 수집이 실패하면 0으로 채우지 않는다(승인 판정 3).
- **좌석 조회**(`get_total`)와 그 결과
  - `get_200`: 200이고 본문을 읽음
  - `get_error`: 200이 아님, 타임아웃, 연결 오류, 본문을 읽지 못함. 종류별로 센다. 조회 오류면 선점을 시도하지 않는다.
- **빈자리 부족**(`insufficient`): 범위 안의 빈자리가 2석 미만이라 선점을 시도하지 않음
- **실제 선점 요청**(`hold_total`)과 그 결과
  - 성공(`hold_201`): 클라이언트가 201 응답을 받은 횟수
  - 충돌(`hold_409_seat_taken`): 409이고 본문의 `code`가 `SEAT_TAKEN`
  - 오류(`hold_error`): 아래의 합. 종류별로 센다.
    - `hold_5xx`, `hold_timeout`, `hold_conn`
    - `hold_unexpected`: 그 밖의 응답. 예: 409 `USER_LIMIT_EXCEEDED`, 400, 404, 422. 코드별로 적는다.
    - 지금 조건에서 `hold_unexpected`는 0이어야 한다.
- **대조식**: 셋 다 요약에 "성립/불성립"과 양변의 값을 적는다.
  - 대조식 0: `iter_started` = `select_started` + `over_skipped`
  - 대조식 1: `select_started` = `get_error` + `insufficient` + `hold_total`
  - 대조식 2: `hold_total` = `hold_201` + `hold_409_seat_taken` + `hold_error`
  - 중단된 반복이 있으면 대조식 1은 성립하지 않을 수 있다. 그때도 값을 그대로 적는다.
- **응답시간**(ms, p50 / p95 / p99 / max / 표본 수)
  - 조회: `get_200`만
  - 선점 성공: `hold_201`만
  - 선점 충돌: `hold_409_seat_taken`만
  - 성공 표본 수와 충돌 표본 수를 따로 적는다(ADR 108행). 오류 응답의 시간은 표본에 넣지 않고 건수만 적는다.
  - 조회 시간에는 1,000행 본문을 받는 시간이 들어간다(계획 487행).
- **클라이언트 관측 시각**(시나리오 시작부터 초, `exec.scenario.startTime` 기준)
  - 첫 빈자리 부족 조회 시각: `insufficient`로 판정한 조회의 응답을 받은 시각 가운데 가장 이른 것
  - 마지막 201 수신 시각: 201 응답을 받은 시각 가운데 가장 늦은 것
  - 두 값은 k6 Trend의 최솟값과 최댓값으로 얻는다. 서버의 커밋 시각이 아니다.
  - 전체 패턴의 첫 빈자리 부족 시각은 "표본 없음"이 기대값이다.
- **0과 표본 없음**(승인 판정 3): 충돌이나 빈자리 부족이 실제 0건이면 유효한 결과다. 해당 응답시간과 관측 시각은 "표본 없음"으로 남긴다.
- **요청별 기록**: k6 CSV(`--out csv`)를 결과 폴더에 둔다. 커밋하지 않는다(`perf/.gitignore`).
  - 고른 좌석 번호와 요청 키는 CSV에 남지 않는다. 성공한 선점의 좌석과 요청 키는 DB에 남는다.

### 3.2 DB에서 읽는 것(애플리케이션 종료 뒤)

- **SQL 실행 확인**: 두 SQL 파일 모두 아래를 확인한 뒤에만 결과로 쓴다.
  - `invariants.sql`: `psql` 종료 코드 0, `invariants-done`과 `tally-done`이 각각 한 번 이 순서로 있고 `tally-done`이 마지막 줄
  - `reset.sql`: 종료 코드 0, 마지막 줄 `reset-done`, 그 뒤 읽은 초기 좌석 수(열차 1·2 각 1,000)와 선점·연결 0
  - 하나라도 어긋나면 "SQL 실패"로 적고 멈춘다. 출력이 비어 있어도 위반 0으로 세지 않는다.
- **불변 조건**: `invariants.sql`
  - `InvariantCheck`의 질의를 그대로 옮긴다: I1 (가)~(마), I2(한도 4), I4, I6, I8, I9, I10
  - 위반 행마다 `violation <이름>: …` 한 줄을 낸다. 위반 건수 = 그 줄 수다.
- **집계**(열차 1)
  - 커밋된 선점 수(`hold` 행 수), 연결 행 수, 활성 연결 수
  - 범위 안의 활성 연결 수
  - 범위 밖의 연결 수: 한 호차 패턴에서는 0이어야 한다.
- **대조**
  - 연결 행 수 = 2 × 커밋된 선점 수(I1 (다)와 같은 값)
  - 커밋된 선점 수와 `hold_201`의 차이를 적는다.
    - 서버가 커밋했지만 클라이언트가 201을 받지 못한 경우가 차이를 만든다. 차이가 있을 때 그 원인을 타임아웃으로 확정하지 않는다. 요청 키를 대조하지 않으면 원인은 "미확정"으로 적는다.
    - `hold_201`이 커밋된 선점 수보다 크면 보고한다.
- **매진 판정**: 열차 1에 커밋된 선점 수로 정한다. k6의 `hold_201`로 정하지 않는다.
  - 한 호차 패턴의 상한: 커밋된 선점 ≤ 25(ADR 109행)
  - 한 호차 패턴의 매진: 커밋된 선점 25, 활성 연결 50, 범위 밖 연결 0
  - `insufficient`가 하나라도 있으면(A호차의 빈자리 0을 관측) 종료 뒤 DB가 위 매진 값과 같아야 한다. 다르면 보고한다.
  - `insufficient`가 0이면 매진 여부는 DB 값으로만 적는다.
- **서버 쪽 참고값**: 열차 1 선점의 `expires_at` 최소·최대 차이(초). 선점 저장 시각의 폭이고 참고로만 적는다.

### 3.3 요약 파일

`perf/results/<시각>-obs[-short]/summary.txt` 하나에 모은다. 내용:

- 커밋, 작업 트리, 호출 인자, k6 버전, DB 버전과 설정(`fsync`, `synchronous_commit` 등, 읽기만 함), HikariCP 크기
- 패턴마다
  - 재시작 줄
  - 예열 줄(참고): 3.1의 반복 수와 대조식
  - 본 실행 줄: 3.1의 반복 수·건수·대조식·시간·관측 시각
  - SQL 줄: 종료 코드와 끝 표시
  - DB 줄: 3.2
  - 불변 조건 위반 건수
  - 비교 성립 조건(2.5): 항목마다 충족/미충족
- 실험 11 문서의 6절에는 이 파일의 줄을 옮긴다. 원본은 고치지 않는다.

## 4. `perf/` 변경안과 실제 사용처

사용처는 `rg`로 찾고 해당 줄을 읽어 확인했다 `[확인]`. "기록용 묶음"은 아래 세 폴더의 일회용 스크립트다. 모두 수량 방식 코드와 `perf` DB를 전제로 만들었고, main에서는 V5 뒤로 이미 돌지 않는다.

- `docs/review-notes/10-2c/`
- `docs/review-notes/11-process-kill/`
- `docs/review-notes/12-request-model/`

1. **`perf/reset.sql`**: 다시 쓴다.
   - 사용처
     - `run-all.sh`의 `reset_data`(`-d perf`)
     - 기록용 묶음: `11-process-kill/bundle-c.sh:102`(`-d perf`), `12-request-model/bundle.sh:109·213`
   - 새 내용
     - 첫 줄 `\set ON_ERROR_STOP on`. 호출 측이 `-v ON_ERROR_STOP=1`을 빠뜨려도 멈춘다.
     - 전체를 `begin; … commit;` 한 트랜잭션으로 묶는다.
       1. DB 이름 확인: `current_database()`가 `seat_obs`가 아니면 예외를 낸다. 옛 묶음을 실수로 돌려도 `perf` DB를 비우지 않게 하려는 것이다.
       2. `truncate reservation, payment_attempt, hold_seat, seat, hold, train, mock_pg.payment restart identity`
       3. 열차 1·2: 1,000석, `unit_price` 30,000, `first_class_unit_price` 50,000
       4. 좌석 2,000행: 계획 246행의 꼴(`generate_series(1, 20)` × `generate_series(1, 50)`, A~E 특등)
     - 중간에 실패하면 아무것도 바뀌지 않는다.
     - 열차 3·4·5(예열·천장·매진)는 넣지 않는다.
   - 호출 측: `run-all.sh`가 `psql`의 종료 코드를 보고, 0이 아니면 멈춘다.
2. **`perf/invariants.sql`**: 다시 쓴다.
   - 사용처
     - `run-all.sh`의 `db_invariants`
     - 기록용 묶음: `11-process-kill/bundle-b.sh:395`, `bundle-c.sh:278`, `12-request-model/bundle.sh:344`
     - 실험 8 문서 92행(기록)
   - 새 내용
     - 첫 줄 `\set ON_ERROR_STOP on`
     - 1번과 같은 DB 이름 확인. 읽기만 하는 파일이지만, 위반 0이 `perf` DB의 결과로 잘못 읽히지 않게 한다.
     - 3.2의 불변 조건(공용 검사와 같은 SQL)
     - 마지막 줄에 `invariants-done`을 낸다.
   - 집계는 같은 파일 뒤쪽에 두고 범위를 `psql -v range=all|car-A`로 받는다. 끝 표시는 `tally-done`이다(승인 판정 2로 한 파일 확정).
   - 호출 측: 종료 코드와 끝 표시를 보고, 없으면 "SQL 실패"로 멈춘다.
3. **`perf/hold-creation.js`**: 다시 쓴다.
   - 사용처: `run-all.sh`의 `k6run`뿐
   - 새 내용
     - 한 반복 = 조회 → 범위 거르기 → (빈자리 부족 | 2석 무작위 선택 → 선점)
     - 환경 변수: `TRAIN`, `RANGE`(`all` | `car-A`), `SEATS`(2), `RATE`, `DURATION`, `RUN`(실행 구분), `BASE`, `OUT`, `PRE`, `MAX`
     - 사용자와 요청 키: 2.1의 꼴(`RUN`과 `exec.scenario.iterationInTest`)
     - 조회와 409 응답의 본문을 읽어야 하므로 `discardResponseBodies`를 끄거나 요청별 `responseType: 'text'`를 쓴다.
     - 3.1의 카운터(`iter_started`, `iter_finished` 포함)·Trend(관측 시각 포함)와 요약 출력(`handleSummary`)
     - `randomSeed`는 부르지 않는다.
     - 수량용 `MODE=hold|get|warmup`은 지운다.
4. **`perf/run-all.sh`**: 실험 11용으로 다시 쓴다. 이름은 그대로 둔다.
   - 새 호출 형식
     - `bash perf/run-all.sh observe`: 본 관측(2절의 값)
     - `bash perf/run-all.sh short`: 짧은 시험
     - 인자가 정확히 하나가 아니거나 둘 중 하나가 아니면 사용법을 출력하고 종료 코드 2로 끝난다.
       - 옛 형식(`pessimistic-lock`, `conditional-update`, `redis`, 둘째 인자 `short`·`rig-check`)도 여기에 걸린다.
       - 이 확인은 스크립트 맨 앞에서 한다. Docker, `psql`, `reset.sql`, 애플리케이션 시작보다 먼저다.
       - 사용법 문구: `usage: bash perf/run-all.sh <observe|short>`와, 옛 방식 인자는 13-2 뒤로 쓰지 않는다는 한 줄
   - 사용처
     - 소유자 직접 실행
     - 기록용 묶음 넷이 `APP_ARGS`의 `spring.datasource.password=`를 `grep`해 비밀번호를 읽는다: `10-2c/bundle-common.sh:19`, `11-process-kill/bundle-b.sh:29`, `bundle-c.sh:27`, `12-request-model/bundle.sh:35`
   - 새 스크립트도 같은 꼴(`--spring.datasource.password=perf`)을 둔다. 다만 그 묶음들은 기록이고 main에서 다시 돌리지 않는다.
   - 남기는 것: 지금 스크립트에서 검증된 부분을 옮긴다.
     - 시작 전 확인: 깨끗한 작업 트리(`observe`만), k6 v2.4.0, Docker, `perf-pg`가 볼륨 `perf-pg-data`로 떠 있음, DB 설정 기록과 `fsync`·`synchronous_commit`·`log_statement` 확인, 포트 18080이 비어 있음
     - `start_app`(`:bootRun`), `listen_pid`, `drain`, `stop_app`
     - 앱 종료 확인과 `seat_obs`의 `train-reservation` 세션 종료 확인
       - 구현: 옛 `redis-rebuild.sh check`의 A(포트, PID, `java.exe` 명령줄 3번 관측)와 B(세션 수)를 옮겼다. 다만 세션을 `pg_terminate_backend`로 끊지 않고 30초 안에 0이 되기를 기다린다. 남으면 멈춘다. 끊으면 진행 중인 트랜잭션의 결과에 끼어들 수 있기 때문이다.
     - 요약과 실패 처리(원자료를 남기고 멈춤)
   - 바꾸는 것
     - 모든 `psql`을 `-d seat_obs`로 바꾸고 `-v ON_ERROR_STOP=1`을 붙인다. 종료 코드를 매번 본다.
     - `perf-pg`가 없으면 만들지 않고 멈춘다. 결정 10에 따라 새 컨테이너를 만들지 않는다.
     - `seat_obs`를 만들지 않는다. 없거나 V1~V6이 적용되지 않았으면 2.3을 안내하고 멈춘다.
     - 방식 인자를 없애고 `--reservation.hold-creation`을 지운다.
     - 2.5의 비교 성립 조건을 요약에 적는다. 미충족이어도 남은 패턴은 돌고, 끝에 "조건 미달"로 표시한다. 불변 조건 위반과 SQL 실패는 그 자리에서 멈춘다.
   - 지우는 것
     - 천장, 몰리지 않을 때, 목표 장면, 처음부터 매진, 표본용 실행(HikariCP 진단)
     - 측정용 Redis와 `redis-rebuild.sh` 호출
     - 시계 감시(Windows 시계, `perf-clock` 컨테이너)
     - `TIME_WAIT` 대기, `window.awk` 호출, `rig-check`
     - 이유는 판정 2의 근거(5절)와 같다.
   - `short`
     - 값: 초당 5회 × 4초(예정 20회), 예열 같은 값, 두 패턴
     - 제어 흐름과 결과 생성만 확인하고 결과로 쓰지 않는다. 결과 폴더 이름에 `-short`가 붙는다.
     - 값은 스크립트에 고정하고 환경 변수로 받지 않는다(지금 스크립트와 같은 이유).
5. **`perf/invariants-redis.sql`, `perf/redis-rebuild.sh`**: 지운다(로드맵).
   - 사용처: `run-all.sh`의 Redis 경로, 기록용 묶음 `11-process-kill/bundle-c.sh:97`, ADR 0010·실험 7의 기록
   - 구현은 `v1-quantity` tag에 남는다. ADR 0010 맨 위에 그 줄이 있다.
6. **`perf/commit-loss-relay/CommitLossRelay.java`**: 지운다(판정 3).
   - 사용처: 실험 7 337행(기록), `10-2b-diff.md`(기록). 실행하는 스크립트는 없다.
   - Redis 방식의 커밋 응답 유실 전용이고, 원본은 `v1-quantity`에 있다.
7. **`perf/window.awk`**: 그대로 둔다. 13-8에서 쓰지 않는다.
   - 사용처: `run-all.sh`의 `measure`뿐. 새 스크립트는 부르지 않는다.
   - 로드맵 목록에 없어 지우지 않는다. 닫기 단계에서 정리할지 본다.
8. **`perf/.gitignore`**: 그대로 둔다.

기록용 묶음과 이전 실험 문서의 본문은 고치지 않는다(기록).

## 5. 판정 결과(1판 판정, 2026-12-10)

1. **2절의 조건 값**: 채택. 요청당 2석, 서로 다른 사용자 400명, 초당 50회 × 8초, 전체 A~T와 한 호차 A, 열차 2 예열, 전체 → 한 호차, 새 DB `seat_obs`
   - 경합 정도는 추론으로 둔다. 충돌 0건도 다른 조건을 채우면 관측 결과다.
2. **`run-all.sh`를 같은 이름으로 다시 쓴다**: 채택
   - 시계 감시, `TIME_WAIT` 대기, `window.awk` 호출, HikariCP 진단은 뺀다.
     - 시계 감시는 ADR 0009의 처리량 비교 장치였다. 관측은 처리량을 기준값과 비교하지 않는다.
     - `TIME_WAIT` 대기는 초당 1,000건 이상의 연속 실행 때문이었다. 이번에는 초당 50회, 실행 넷이다.
     - 옛 스크립트는 `v1-quantity` tag에 남는다.
   - 앱 종료와 DB 세션 종료 확인은 남긴다.
   - 옛 방식 인자로 부르면 DB 초기화 전에 사용법을 내고 끝난다(4절 4).
3. **`CommitLossRelay.java`**: 지운다.
4. **커밋 둘**: 채택
   - 커밋 1: 실험 11의 1~5절(고정 조건), 스크립트, 이 작업 지시(승인), 로드맵 진행 기록. 소유자는 이 커밋에서 실행한다.
   - 커밋 2: 실험 11의 6~7절(관측 결과), 완료 판정, 로드맵 `[x]`
5. **확인 역할**: 조정됨
   - Claude Code: `bash -n`, SQL·JS 정적 대조, 변경 범위 확인(8.1). 컨테이너를 만들지 않고 DB에 연결하지 않는다.
   - 소유자: 첫 준비(2.3), 부하 전 SQL 확인(8.2), 짧은 시험, 본 실행. 모두 기존 `perf-pg` 안의 `seat_obs`에서 한다(결정 10, ADR 34행).

## 6. 허용 범위와 금지 범위

허용(작업 지시 승인 뒤):

- `perf/reset.sql`, `perf/invariants.sql`, `perf/hold-creation.js`, `perf/run-all.sh`를 4절대로 고침
- `perf/invariants-redis.sql`, `perf/redis-rebuild.sh`, `perf/commit-loss-relay/`를 지움
- 새 `docs/experiments/11-seat-observation.md`: 1~5절은 커밋 1, 6~7절은 커밋 2
- 로드맵 13-8의 진행 기록과 `[x]`, 이 문서의 상태

금지:

- `src/main`, `src/test`, `application.yaml`, 마이그레이션, 의존성
- `perf-pg` 안의 `perf` DB에 연결해 읽거나 쓰는 것. `pg_isready`는 예외다.
- Claude Code가 컨테이너를 만들거나, `seat_obs`를 만들거나, `perf-pg`에 연결하거나, k6·애플리케이션을 측정용으로 돌리는 것
- Docker 볼륨의 삭제, 범위를 지정하지 않는 정리 명령, 직접 만들지 않은 컨테이너의 삭제
- `perf/window.awk`, 기록용 묶음(`docs/review-notes/`), 이전 실험 문서의 본문
- 명세, ADR, 계획 문서, `CLAUDE.md`. 과도기 문장은 13단계 닫기 때 정리한다.
- 실험 11 문서 1~5절에 고정한 값을 실행 뒤에 바꾸는 것
- push, 원격, 브랜치, tag, 이미 만든 커밋의 수정

## 7. 완료 기준

로드맵 13-8 줄과 ADR 177행에 맞춘다.

- 커밋 1
  - 조건(2절)이 실험 11 문서 1~5절에 고정돼 있다. 2.3의 첫 준비 순서와 2.5의 비교 성립 조건을 포함한다.
  - 스크립트가 4절대로 바뀌었고 8.1의 확인을 통과했다.
    - 옛 인자와 인자 없음이 DB·Docker에 닿기 전에 사용법과 종료 코드 2로 끝난다(정적 대조와 인자 확인만으로 확인).
    - 불변 조건과 집계가 `invariants.sql` 한 파일이고, 호출 측이 종료 코드와 두 표식의 순서를 확인한다(승인 판정 2).
- 소유자 실행(커밋 1에서)
  - 2.3의 첫 준비와 8.2의 SQL 확인을 통과했다. DB 이름 거절 시험은 종료 코드 비정상과 `reset.sql` 고유 문구가 둘 다 있을 때만 통과다(승인 판정 1).
  - 본 실행 한 번에서 두 패턴의 관측 묶음이 나왔다.
- 커밋 2: 실험 11 문서 6절에 패턴마다 아래가 있다.
  - 예정 400, k6 반복 시작, 좌석 선택 시작, 초과 생략, `dropped_iterations`, 중단된 반복
  - 세 대조식과 성립 여부
  - 성공·충돌·오류의 구분
  - 응답시간과 표본 수(조회, 선점 성공, 선점 충돌)
  - 첫 빈자리 부족 조회 시각과 마지막 201 수신 시각(클라이언트 관측)
  - 커밋된 선점 수, 활성 연결, 범위 밖 연결과 `hold_201`의 차이. 한 호차의 상한·매진 대조
  - 불변 조건 위반 건수
  - 2.5의 비교 성립 조건 충족 여부
- 불변 조건 위반 0은 `invariants.sql`이 종료 코드 0이고 두 끝 표시를 순서대로 낸 실행에서만 인정한다. 출력이 비어 있거나 끝 표시가 없으면 위반 0이 아니라 "SQL 실패"다.
- 두 패턴 모두 2.5를 채우고, 위반 0이고, 9절의 "소유자 실행" 항목이 하나도 없으면 관측 완료다(승인 판정 4).
  - 대조식이 모두 맞아도 `hold_unexpected` > 0, `hold_201` > 커밋된 선점 수, 매진 관측과 DB 상태의 불일치가 있으면 완료가 아니다. 원자료를 보존하고 판정을 요청한다.
  - 모든 조회가 실패해 좌석 선택 자체를 관측하지 못한 실행도 완료가 아니다.
  - 2.5를 채우지 못한 패턴은 원자료와 함께 "조건 미달"로 보고하고, 다시 실행할지 판정을 받는다.
- 실험 11 문서 7절에 한계가 적혀 있다.
  - 한 호차 성공 표본이 작다(최대 25).
  - 씨앗을 고정하지 않아 같은 선택이 다시 나오지 않는다.
  - 관측 시각은 클라이언트 기준이다.
  - `hold_201`과 커밋된 선점 수의 차이는 원인을 확정하지 않았다(차이가 있을 때).
  - 두 번의 관측이 입증하지 않는 것(ADR 112행)
- `perf` DB와 볼륨이 그대로이고, `seat_obs`의 이름을 보고했다.

## 8. 검증 명령

### 8.1 Claude Code(구현 때)

- `bash -n perf/run-all.sh`
- 인자 확인: `bash perf/run-all.sh`, `bash perf/run-all.sh pessimistic-lock short`, `bash perf/run-all.sh redis`, `bash perf/run-all.sh observe extra`가 종료 코드 2와 사용법을 내는지
  - 먼저 정적 대조로 인자 확인이 스크립트 맨 앞이고 그 앞에 Docker·`psql`·`gradlew` 명령이 없음을 본다. 그래야 이 네 줄을 돌려도 DB와 컨테이너에 닿지 않는다. 앞에 다른 명령이 있으면 돌리지 않고 보고한다.
- SQL 정적 대조
  - `invariants.sql`의 질의와 `src/test/kotlin/com/example/trainreservation/support/InvariantCheck.kt`의 질의를 항목마다 나란히 놓고 차이를 적는다.
  - `reset.sql`의 열 이름을 `V1`~`V6` 마이그레이션과 대조한다.
  - 두 파일의 첫 줄 `\set ON_ERROR_STOP on`, `reset.sql`의 `begin`/`commit`과 DB 이름 확인 위치(트랜잭션 첫 문장, 쓰기 문장보다 앞), 끝 표시(`reset-done`, `invariants-done`, `tally-done`)
  - `run-all.sh`가 두 SQL의 종료 코드와 표식(순서 포함)을 확인하고, `tee`로 종료 코드를 가리지 않는지
  - 요약 수집 실패 때 0으로 채우지 않는지, 예정 횟수가 `short` 20·`observe` 400인지
- JS 정적 대조
  - 요청 경로·본문·헤더를 컨트롤러와 대조한다.
  - 응답 필드(`seats[].seat`, `status`, `code`)를 응답 클래스와 대조한다.
  - 모든 갈래가 `iter_finished`를 더하는지, 카운터가 3.1의 두 대조식을 만들 수 있는지
- 사용처 재확인: `rg -n 'perf/(reset|invariants|run-all|hold-creation|window|redis-rebuild|invariants-redis)|CommitLossRelay' --glob '!build' --glob '!perf/results'`
- 변경 범위: `git diff --stat e2df8db -- src` 비어 있음, `git status`, `git diff --stat`가 6절 허용 파일만

### 8.2 소유자(부하 전, `seat_obs`에서)

실험 11 문서 4절에 아래 꼴로 적는다. 비밀번호는 문서에서 가린다.

- 첫 준비(2.3)
  - `docker exec perf-pg psql -X -U perf -d postgres -Atc "select count(*) from pg_database where datname = 'seat_obs'"`
  - 0일 때만: `docker exec perf-pg psql -X -U perf -d postgres -v ON_ERROR_STOP=1 -c "create database seat_obs owner perf"`
  - 애플리케이션을 `seat_obs` 주소로 띄우고 시작 로그에서 Flyway 적용을 본 뒤 내린다.
  - `select version, success from flyway_schema_history order by installed_rank`: V1~V6, 모두 `t`
- SQL 확인
  - `reset.sql`: `docker exec -i perf-pg psql -X -U perf -d seat_obs -q -v ON_ERROR_STOP=1 < perf/reset.sql`, 종료 코드 0, 마지막 줄 `reset-done`
  - `select train_id, count(*) from seat group by train_id`: 열차 1·2 각 1,000
  - `invariants.sql`(`-v range=all`, `-v range=car-A`): 종료 코드 0, `violation` 줄 0, `invariants-done` 뒤 `tally-done`이 마지막 줄
  - DB 이름 거절 시험(승인 판정 1): `docker exec -i -e PGOPTIONS='-c default_transaction_read_only=on' perf-pg psql -X -U perf -d postgres -q -v ON_ERROR_STOP=1 < perf/reset.sql`
    - 통과 증거는 둘 다: 종료 코드 비정상(`ON_ERROR_STOP`이면 3), 출력의 `reset.sql: database name mismatch (connected to postgres, expected seat_obs)`
    - 테이블 부재(`relation … does not exist`)나 읽기 전용 위반(`cannot execute … in a read-only transaction`)으로 실패하면 이름 확인이 작동했다는 증거가 아니다.
    - 읽기 전용 연결이라 이름 확인이 작동하지 않아도 `postgres` DB는 바뀌지 않는다.
    - `perf` DB로는 이 확인을 하지 않는다.
- 짧은 시험: `bash perf/run-all.sh short`
- 본 실행: `bash perf/run-all.sh observe`(깨끗한 작업 트리, 커밋 1)

## 9. 멈추고 보고할 조건

- 조건 값을 실행 전에 바꿔야 한다고 판단될 때(문서부터 고친다)
- 8.1에서 아래가 나왔을 때
  - `InvariantCheck`와 다른 질의
  - 인자 확인 앞에 Docker·DB 명령이 있음
  - 6절 밖의 변경
- 8.2에서 아래가 나왔을 때(소유자)
  - Flyway V1~V6 중 빠지거나 실패한 것
  - `seat_obs`에서의 SQL 실패: `reset.sql`이나 `invariants.sql`의 종료 코드가 0이 아님, 끝 표시가 없거나 순서가 다름, 초기 좌석 수가 다름, 위반이 나옴
  - DB 이름 거절 시험(`postgres`, 읽기 전용 연결)의 결과가 예상과 다름. 이 시험은 실패하는 것이 예상이다. 아래는 모두 멈출 조건이다.
    - 종료 코드 0
    - 종료 코드는 비정상인데 `reset.sql` 고유 문구가 없음(테이블 부재, 읽기 전용 위반 등 다른 이유의 실패)
  - 이 거절 시험의 예상 실패는 "SQL 실패"가 아니다. 반대로 `seat_obs`에서 나는 실패는 어떤 것이든 "SQL 실패"다.
- 소유자 실행에서 아래가 나왔을 때. 원자료를 남기고, 해석하기 전에 보고한다.
  - 불변 조건 위반
  - SQL 실패(종료 코드 0 아님, 끝 표시가 없거나 순서가 다름)
  - `hold_unexpected` > 0
  - 세 대조식 가운데 성립하지 않는 것(조건 미달)
  - 좌석 선택 시작 ≠ 예정(`observe` 400, `short` 20), `dropped_iterations` > 0, 중단된 반복 > 0, 요약 수집 실패(조건 미달)
  - 좌석 선택을 관측하지 못함: 성공한 조회가 0건, 또는 조회는 됐는데 선점 요청과 빈자리 부족이 모두 0건
  - 한 호차의 커밋된 선점이 25를 넘음
  - `insufficient`가 있는데 커밋된 선점 25·활성 연결 50·범위 밖 연결 0이 아님
  - `hold_201`이 커밋된 선점 수보다 큼
  - 전체 패턴에서 빈자리 부족이 0이 아님
  - `run-all.sh`는 조건 미달이면 남은 패턴을 돌고, 나머지 항목에서는 그 자리에서 멈춘다(`seat_obs`를 초기화하지 않는다).
- `perf` DB나 볼륨에 영향이 생길 수 있는 단계를 찾았을 때

## 10. 보고 항목(작업 규칙 8절)

1. 바꾼 파일과 요약(지운 파일 포함)
2. 조건과 근거, 실험 11 문서의 대응
3. 실행한 명령과 결과
   - Claude Code의 확인(8.1)
   - 소유자 실행의 요약 줄(8.2, 짧은 시험, 본 실행)
4. 추측했거나 임의로 정한 것
5. 명세나 ADR의 변경 제안
6. 읽기 안내: 실험 11 문서 1~5절 → `perf/hold-creation.js` → `perf/run-all.sh` → `perf/invariants.sql`
