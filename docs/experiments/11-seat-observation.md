# 실험 11. 좌석 선택 관측

2차 · 좌석 버전(13단계, main). 1차(수량 버전)의 실험 2~9와 조건이 다르다.

- 상태: 완료(2026-12-10). 관측 실행 `20261210-134727-obs`(커밋 `d47ae1f`), 반복 수 보정(3.5)
- 날짜: 2026-12-10
- 기준: [ADR 0013](../adr/0013-seat-assignment.md) "관측과 그 해석"(104~113행)·결정 10·완료 기준 177행, [13-8 작업 지시](../adr/13-8-work-instruction.md), 13단계 계획 4절 "관측(13-8)"

1~5절은 실행 전에 정한 값이다. 실행 중에 바꾸지 않는다. 바꿔야 하면 멈추고 이 문서를 먼저 고친다(3.5가 그 기록이다). 6~7절은 실행 뒤에 채웠다.

## 1. 질문

스크립트가 좌석 조회로 빈자리를 보고 그중에서 무작위로 골라 선점을 요청할 때, 고르는 범위만 다른 두 패턴에서 무엇이 관측되는가.

- 전체 패턴: 열차 한 편의 1,000석에서 고른다.
- 한 호차 패턴: 한 호차 50석에서 고른다.

관측은 후속 조사 대상을 찾는 데 쓴다. 아래는 입증하지 않는다(ADR 0013 112행).

- Redis 도입의 효과
- 교착이 없다는 것
- 처리 성능

## 2. 환경

- 기준 커밋: 이 문서의 1~5절과 스크립트를 담은 커밋(13-8 커밋 1). main 코드는 바꾸지 않는다.
- DB: 기존 `perf-pg` 컨테이너(`postgres:18`, `127.0.0.1:15432`, 볼륨 `perf-pg-data`) 안의 새 DB `seat_obs`(소유자 `perf`)
  - 새 컨테이너와 볼륨을 만들지 않는다.
  - 같은 컨테이너의 `perf` DB(수량 버전)는 보존 대상이다(ADR 0013 결정 10). 연결하지 않는다.
  - `perf`로 시작하지 않는 이름을 써서 보존 대상과 헷갈리지 않게 한다. 11·12단계의 `kill_b`, `req_pg`처럼 용도를 이름에 둔다.
- 부하 도구: Windows에서 직접 실행하는 k6 v2.4.0(ADR 0009). `perf/run-all.sh`가 시작할 때 버전을 확인한다.
- 애플리케이션: `./gradlew :bootRun`, 패턴마다 새로 띄우고 끝나면 내린다.
  - 시작 인자: `--server.port=18080`, `seat_obs` 주소, 사용자 `perf`, 비밀번호(가림), `--reservation.expiration.enabled=false`, `--reservation.recovery.enabled=false`
  - 나머지는 `application.yaml` 그대로다: 선점 유지 5분, 1인 한도 4석, HikariCP 최대 10, Tomcat 기본값, 결제 구현 `fake`
- 격리 수준: READ COMMITTED(애플리케이션 기본)
- 스크립트: `perf/run-all.sh`, `perf/hold-creation.js`, `perf/reset.sql`, `perf/invariants.sql`. `./gradlew build`에 들어가지 않는다.

## 3. 조건

### 3.1 두 패턴에 같은 것

- **열차 상태**: 패턴마다 `perf/reset.sql`로 같은 빈 상태를 만든다.
  - 열차 1(관측용): 1,000석(A~T호차 × 50번, A~E호차 특등), 활성 연결 0
  - 열차 2(예열용): 같은 구성
  - 단가: 일반 30,000, 특등 50,000(시드와 같음)
  - `restart identity`라서 좌석 id도 두 패턴에서 같다.
- **요청당 좌석 수**: 2석
  - 근거: 계획과 ADR의 상한 예시가 2석이다(25건).
  - 1인 한도(4석) 안이라 한도 거절이 섞이지 않는다.
  - 한 호차에 남는 빈자리는 늘 짝수(50 − 2s)다. 그래서 빈자리 부족은 0석일 때만 생긴다.
- **좌석 선택 시작 예정 횟수(= 사용자 수)**: 패턴마다 400
  - 예정 횟수는 좌석 선택 시작의 상한이다. k6가 시작한 반복 수, 좌석 선택 시작 수, 초과 생략 수를 따로 적는다(3.5, 5.1).
  - `iterationInTest`가 예정 횟수 이상인 반복은 조회 전에 끝내고 초과 생략으로 센다. 그 반복은 사용자와 요청 키를 쓰지 않는다.
  - 시작마다 다른 사용자와 요청 키를 쓴다.
    - 사용자: `<실행 구분>-u-<iterationInTest>`
    - 요청 키: `<실행 구분>-k-<iterationInTest>`
    - 실행 구분: `<결과 폴더 시각>-<패턴>-<warmup|main>`
  - 예열과 본 실행은 k6를 따로 실행하므로 `exec.scenario.iterationInTest`가 둘 다 0부터 시작한다. 실행 구분이 그 겹침을 막는다. `iterationInTest`는 시나리오 안에서 가상 사용자 사이에도 겹치지 않는다(k6 v2.4.x 문서).
  - 사용자와 요청 키는 100자(`varchar(100)`, 헤더 길이 상한) 안이다.
  - 근거
    - 한 사용자가 한 번만 고르므로 1인 한도와 같은 사용자의 권고 락이 결과에 끼지 않는다.
    - 400 × 2 = 800석 < 1,000석이라 전체 패턴은 구조상 매진에 닿지 않는다. 전체 패턴의 빈자리 부족은 0이어야 한다.
- **시작 속도와 길이**: 초당 50회, 8초(k6 `constant-arrival-rate`)
  - 근거 `[추론]`
    - 경합은 한 사용자의 조회부터 선점 커밋까지의 구간에 다른 사용자의 조회가 끼어들 때 생긴다.
    - 그 구간이 수십 ms라면, 초당 50회에서는 시작마다 평균 1회 안팎이 겹친다. 초당 20회에서는 한 호차가 매진되는 몇 초 동안 겹침이 드물다.
    - 초당 100회 × 4초도 같은 400회지만, 실행이 너무 짧아 예열 뒤의 안정 구간이 거의 없다.
  - 구간 길이는 측정하지 않았다. 실제로 얼마나 경합할지는 추론이다. 충돌이 0건이어도 3.4의 조건을 채우면 관측 결과로 기록한다.
- **실행 시간**: k6 실행 한 번은 시작 8초에 `gracefulStop` 90초를 더한 98초 안에 끝난다. 패턴 하나(예열과 본 실행)는 196초 안이다. 애플리케이션 시작·종료는 이 시간에 넣지 않는다.
  - 이 시간 안에 모든 반복이 끝난다고 가정하지 않는다. 조회와 선점에 각각 60초 타임아웃이 있어 반복 하나가 약 120초까지 걸릴 수 있고, 98초를 넘기면 k6가 그 반복을 중단한다. 중단된 반복은 5.1에서 세고 3.4에 넣는다.
  - 반환이 없다는 전제는 선점 유지 5분보다 짧은 실행과 만료 작업 끄기가 받친다. 스크립트는 결제와 취소를 하지 않는다.
- **조회와 선점 사이**: 기다리지 않는다(생각 시간 0). 충돌 뒤 다시 고르지 않는다(재시도 없음).
- **무작위 선택**: 조회 본문에서 `status = AVAILABLE`이고 범위 안인 좌석을 모은다. 그 가운데 서로 다른 2석을 균등하게 고른다(부분 Fisher–Yates, `Math.random`).
  - 짝 좌석을 우선하지 않는다.
  - 씨앗은 고정하지 않는다. k6에는 `randomSeed()`가 있지만 부르지 않는다.
  - 이유 `[추론]`: 어느 반복이 어느 가상 사용자에서 돌지, 조회가 어떤 순서로 커밋을 보는지는 실행마다 다르다. 씨앗을 고정해도 같은 선택이 다시 나온다고 보기 어렵다.
- **빈자리 부족**: 범위 안의 빈자리가 2석보다 적으면 선점을 요청하지 않고 "빈자리 부족"으로 센다. 충돌로 세지 않는다(ADR 0013 107행).
- **예열**: 본 실행 직전에 열차 2에서 같은 값으로 돈다(전체 범위, 초당 50회, 8초, 예정 400회, 같은 상한). 결과로 쓰지 않는다. 열차 1은 빈 채로 남는다.
- **k6**: 요청 타임아웃 60초, `gracefulStop` 90초, 가상 사용자 미리 50·최대 200
- **짧은 시험**(`short`): 초당 5회 × 4초(예정 20회), 예열 같은 값, 두 패턴. 제어 흐름과 결과 생성만 확인하고 결과로 쓰지 않는다. 결과 폴더 이름에 `-short`가 붙는다.

### 3.2 패턴마다 다른 것

- **전체 패턴**(`all`): 열차 1의 A~T호차 1,000석에서 고른다.
- **한 호차 패턴**(`car-A`): 열차 1의 A호차 50석(A1~A50, 특등)에서 고른다. 등급은 경합과 무관하고, 계획과 테스트의 예시 좌석이 A호차다.
- **조회 방식**: 두 패턴 모두 같은 API(`GET /trains/1/seats`)에서 1,000행을 받고, 범위는 스크립트가 거른다.
  - 맞춘 것은 조회 방식과 행 수다. 조회 응답시간이 두 패턴에서 같다고 보지 않는다. 패턴마다 측정값으로 남긴다.
- **순서**: 전체 → 한 호차. 패턴 사이에 애플리케이션을 내리고 DB를 초기화하므로 순서의 영향은 작다고 본다 `[추론]`.

### 3.3 패턴 하나의 순서

4.1의 첫 준비를 마친 뒤 `perf/run-all.sh`가 패턴마다 아래를 한다.

1. `seat_obs`에 `train-reservation` 세션이 없음을 확인
2. `reset.sql`: 종료 코드 0, 마지막 줄 `reset-done`, 초기 상태(열차 1·2 좌석 각 1,000, 선점 0, 연결 0, 열차 2개)
3. 애플리케이션 시작
4. 시작 뒤 확인: `GET /trains/1`, `/trains/2`의 `availableSeats` 1000, `GET /trains/1/seats`의 `AVAILABLE` 1,000개, `train-reservation` 세션 1개 이상
5. 예열(열차 2)
6. 본 실행(열차 1)
7. 처리 중인 요청 정리: `state <> 'idle'` 세션이 연속 3초 0(120초 안)
8. 애플리케이션 종료와 종료 확인
   - 포트 18080이 비고, 내린 PID가 끝나고, main 클래스가 명령줄에 든 `java.exe`가 없다(1초 간격 3번).
   - `seat_obs`의 `train-reservation` 세션이 30초 안에 0이 된다. 스크립트는 세션을 끊지 않고 기다리기만 한다.
9. `invariants.sql`(5.2, 5.3)

### 3.4 비교 성립 조건

두 패턴 각각 본 실행이 아래를 모두 채워야 두 패턴을 비교하는 관측으로 쓴다.

- 좌석 선택 시작(`select_started`) = 예정(관측 400, 짧은 시험 20)
- `dropped_iterations` 0
- 중단된 반복 0(`iter_started` − `iter_finished`. k6 출력의 interrupted 수가 있으면 그것도 0)
- 5.1의 세 대조식(반복 수, 좌석 선택 결과, 선점 결과)이 성립
- 요약 수집 성공(5.1)
- `invariants.sql`이 종료 코드 0이고 두 끝 표시가 순서대로 있음(5.3)

채우지 못한 실행은 원자료(요약, k6 출력, CSV, SQL 출력, 애플리케이션 로그)를 지우지 않고 남긴다. 그 실행은 "조건 미달"로 보고하고 두 패턴 비교에 쓰지 않는다. 스크립트는 남은 패턴을 돌고 끝에 표시한다. 다시 실행할지는 판정을 받는다.

### 3.5 반복 수 보정 기록(2026-12-10)

- **최초 실행**: `9aab663`에서 소유자가 짧은 시험과 관측을 한 번씩 돌렸다. 원자료와 당시 판정을 그대로 보존한다.
  - `perf/results/20261210-132619-obs-short/`, `perf/results/20261210-133021-obs/`
  - 당시 판정: 두 실행 모두 두 패턴이 "조건 미달"이다. 사유는 하나, `started=21!=planned 20`(짧은 시험)과 `started=401!=planned 400`(관측)이다.
  - 그 밖의 항목: 불변 조건 위반 0, `hold_unexpected` 0, 두 대조식 성립, `dropped_iterations` 0, 중단 0, 5.4 항목 없음
  - k6가 시작한 반복 수(예열 포함 8회): 짧은 시험은 all 예열 21, all 본 실행 21, car-A 예열 20, car-A 본 실행 21이다. 관측은 all 예열 400, all 본 실행 401, car-A 예열 401, car-A 본 실행 401이다.
  - 이 실행들은 두 패턴 비교에 쓰지 않는다.
- **원인 설명**: 예정 + 1번째 반복은 시나리오의 끝 경계(관측 8.0초, 짧은 시험 4.0초)에서 시작됐다 `[추론]`.
  - 근거: k6 진행 줄이 8.0초에 399 다음 401이다. 관측 all의 마지막 201 수신이 8.012초이고, 만료 시각 폭이 7.995초다.
  - CSV의 요청 시각으로 대조하지 않았고, k6 내부 규칙도 확인하지 않았다.
  - k6 문서(v2.4.x)는 `constant-arrival-rate`의 시작 수를 "about"으로만 적는다. "실제 시작 = 예정"은 문서로 확인한 조건이 아니었다.
- **보정**(판정 안 C)
  - k6가 시작한 반복(`iter_started`)과 실제 좌석 선택 시작(`select_started`)을 나눈다.
  - `exec.scenario.iterationInTest`(시나리오 안에서 0부터 매기는 고유하고 순차적인 번호, k6 문서 `k6/execution`)가 예정 횟수 이상인 반복은 조회 전에 끝내고 `over_skipped`로 센다.
  - 대조식 0 `iter_started` = `select_started` + `over_skipped`를 더한다. 기존 첫 대조식의 왼쪽은 `select_started`다. 선점 결과 대조식과 누락·중단 0 조건은 그대로다.
  - 예열에도 같은 상한을 적용한다. 예열 결과는 계속 참고용이다.
  - 속도, 길이, 요청당 좌석 수, 선택 범위는 바꾸지 않았다.

## 4. 실행 절차

소유자가 커밋 1에서 Git Bash로 한다(PowerShell에서는 `& 'C:\Program Files\Git\bin\bash.exe' …`). 비밀번호는 이 문서에서 가린다. 명령의 `perf/`는 저장소 루트 기준이다.

### 4.1 첫 준비(한 번)

순서는 이것 하나뿐이다. `run-all.sh`는 DB를 만들지 않고, `seat_obs`가 없거나 V1~V6이 적용되지 않았으면 이 절을 안내하고 멈춘다.

1. 관리용 `postgres` DB에서 `seat_obs`가 있는지 본다.

   ```
   docker exec perf-pg psql -X -U perf -d postgres -Atc "select count(*) from pg_database where datname = 'seat_obs'"
   ```

2. 결과가 0일 때만 만든다.

   ```
   docker exec perf-pg psql -X -U perf -d postgres -v ON_ERROR_STOP=1 -c "create database seat_obs owner perf"
   ```

3. 애플리케이션을 `seat_obs` 주소로 띄운다. 시작 로그에서 Flyway가 V1~V6을 적용한 것을 본 뒤 Ctrl+C로 내린다.

   ```
   ./gradlew :bootRun --args="--server.port=18080 --spring.datasource.url=jdbc:postgresql://localhost:15432/seat_obs --spring.datasource.username=perf --spring.datasource.password=(가림) --reservation.expiration.enabled=false --reservation.recovery.enabled=false"
   ```

4. Flyway 기록: V1~V6, 모두 `t`

   ```
   docker exec perf-pg psql -X -U perf -d seat_obs -Atc "select version, success from flyway_schema_history order by installed_rank"
   ```

5. 포트 18080이 비었고(`netstat -ano | grep ':18080 '`에 `LISTENING` 없음) `seat_obs`에 `train-reservation` 세션이 없는지 본다.

   ```
   docker exec perf-pg psql -X -U perf -d seat_obs -Atc "select count(*) from pg_stat_activity where datname = 'seat_obs' and application_name = 'train-reservation'"
   ```

6. 첫 `reset.sql`과 4.2의 확인을 한다.

### 4.2 부하 전 SQL 확인

1. `reset.sql`: 종료 코드 0, 마지막 줄 `reset-done`

   ```
   docker exec -i perf-pg psql -X -U perf -d seat_obs -q -v ON_ERROR_STOP=1 < perf/reset.sql; echo "exit=$?"
   ```

2. 초기 좌석 수: 열차 1·2 각 1000

   ```
   docker exec perf-pg psql -X -U perf -d seat_obs -Atc "select train_id, count(*) from seat group by train_id order by train_id"
   ```

3. `invariants.sql`을 두 범위로: 둘 다 종료 코드 0, `violation` 줄 0, `invariants-done` 다음에 `tally-done`이 마지막 줄

   ```
   docker exec -i perf-pg psql -X -U perf -d seat_obs -q -v ON_ERROR_STOP=1 -v range=all < perf/invariants.sql; echo "exit=$?"
   docker exec -i perf-pg psql -X -U perf -d seat_obs -q -v ON_ERROR_STOP=1 -v range=car-A < perf/invariants.sql; echo "exit=$?"
   ```

   - 출력을 `tee`로 파일에 남길 때는 파이프가 psql의 종료 코드를 가리지 않게 `${PIPESTATUS[0]}`을 본다(또는 `set -o pipefail`). `run-all.sh`는 `tee`를 쓰지 않고 파일로 바로 보낸다.

4. DB 이름 거절 시험: 관리용 `postgres` DB에 읽기 전용 연결로 실제 `reset.sql`을 넣는다.

   ```
   docker exec -i -e PGOPTIONS='-c default_transaction_read_only=on' perf-pg psql -X -U perf -d postgres -q -v ON_ERROR_STOP=1 < perf/reset.sql; echo "exit=$?"
   ```

   - `PGOPTIONS`는 이 연결의 세션 기본값만 정한다(PostgreSQL 문서 19.1.4). 이 연결에서는 어떤 쓰기도 실패하므로, 이름 확인이 작동하지 않아도 `postgres` DB는 바뀌지 않는다.
   - 통과 증거는 둘 다 있어야 한다.
     - 종료 코드가 0이 아니다(psql은 `ON_ERROR_STOP`으로 멈추면 3을 돌려준다).
     - 출력에 `reset.sql: database name mismatch (connected to postgres, expected seat_obs)`가 있다. 이 문구는 `reset.sql`에만 있다.
   - 아래로 실패하면 이름 확인이 작동했다는 증거가 아니다. 통과로 적지 않고 멈춘다.
     - 테이블이 없다는 오류(`relation "…" does not exist`)
     - 읽기 전용 위반(`cannot execute … in a read-only transaction`)
     - 그 밖의 오류, 또는 종료 코드 0
   - `perf` DB로는 이 시험을 하지 않는다.

### 4.3 짧은 시험과 관측

```
bash perf/run-all.sh short
bash perf/run-all.sh observe
```

- 보정 뒤(3.5)에는 `short`를 먼저 돌린다. 두 패턴 모두 `select_started=20`이고 3.4의 나머지 조건을 채웠을 때만 `observe`로 간다. `short`가 조건 미달이면 그 단계에서 멈추고 판정을 받는다.

- `short`는 작업 트리가 깨끗하지 않아도 돈다(경고를 남긴다). `observe`는 깨끗한 작업 트리에서만 돈다.
- 인자는 `observe`나 `short` 하나뿐이다. 그 밖의 인자, 인자 없음, 옛 형식(`pessimistic-lock`, `conditional-update`, `redis`, 둘째 인자 `short`·`rig-check`)은 Docker와 DB에 닿기 전에 사용법을 내고 종료 코드 2로 끝난다.
- 결과: `perf/results/<시각>-obs[-short]/`. 커밋하지 않는다(`perf/.gitignore`).
  - `summary.txt`: 요약 하나
  - `<실행 구분>-summary.txt`, `-summary.json`, `-k6.log`: k6 요약과 출력. 본 실행은 `<실행 구분>.csv`(요청별 기록)도 남긴다.
  - `<패턴>-reset.txt`, `<실행 구분>-invariants.txt`: SQL 출력 원본
  - `app-<패턴>.log`, `run.log`
- 마지막 줄: `run-all: finished - summary: …`, 조건 미달이면 `run-all: finished with conditions not met in: … - summary: …`, 멈추면 `run-all: stopped at <단계> - summary: …`
- 실행 뒤 `seat_obs`는 지우지 않는다. 지울지는 소유자가 정한다.

## 5. 기록과 판정

### 5.1 k6가 세는 것(본 실행마다)

- **반복 수**
  - 예정 횟수: 속도 × 길이(관측 400, 짧은 시험 20). 좌석 선택 시작의 상한
  - k6 반복 시작(`iter_started`): 반복 첫 줄에서 1 더함
  - 좌석 선택 시작(`select_started`): `iterationInTest` < 예정 횟수인 반복. 조회 직전에 1 더함
  - 초과 생략(`over_skipped`): `iterationInTest` ≥ 예정 횟수인 반복. 조회 없이 끝남
  - 끝난 반복(`iter_finished`): 반복이 어느 갈래로든 끝나는 곳에서 1 더함
  - 중단된 반복 = `iter_started` − `iter_finished`. k6 출력의 "N complete and M interrupted iterations"가 있으면 M도 적는다.
  - 스크립트 예외로 끝난 반복(`iter_exception`): 0이어야 한다. 좌석 선택 시작 뒤의 예외면 대조식 1이, 그 앞이면 대조식 0이 깨진다.
  - `dropped_iterations`: k6 요약 값
- **좌석 조회**: `get_total` = `get_200` + `get_error`
  - `get_200`: 200이고 본문을 읽음
  - `get_error`: 타임아웃, 연결 오류, 5xx, 그 밖의 200 아님, 본문을 읽지 못함(종류별). 조회 오류면 선점을 시도하지 않는다.
- **빈자리 부족**(`insufficient`)
- **선점**: `hold_total` = `hold_201` + `hold_409_seat_taken` + `hold_error`
  - `hold_201`: 클라이언트가 201을 받은 횟수
  - `hold_409_seat_taken`: 409이고 본문의 `code`가 `SEAT_TAKEN`
  - `hold_error` = `hold_5xx` + `hold_timeout` + `hold_conn` + `hold_unexpected`
  - `hold_unexpected`: 그 밖의 응답. 409 `USER_LIMIT_EXCEEDED`, 그 밖의 409, 400, 404, 422, 나머지로 나눠 센다. 지금 조건에서는 0이어야 한다.
- **대조식**: 셋 다 요약에 양변의 값과 성립 여부를 적는다.
  - 대조식 0(반복 수): `iter_started` = `select_started` + `over_skipped`
  - 대조식 1(좌석 선택 결과): `select_started` = `get_error` + `insufficient` + `hold_total`
  - 대조식 2(선점 결과): `hold_total` = `hold_201` + `hold_409_seat_taken` + `hold_error`
- **응답시간**(ms, p50 / p95 / p99 / max / 표본 수): 조회는 `get_200`만, 선점 성공은 `hold_201`만, 선점 충돌은 `hold_409_seat_taken`만. 오류 응답의 시간은 표본에 넣지 않고 건수만 적는다. 조회 시간에는 1,000행 본문을 받는 시간이 들어간다.
- **클라이언트 관측 시각**(시나리오 시작부터 초, `exec.scenario.startTime` 기준): 첫 빈자리 부족 조회의 응답 수신 시각(가장 이른 것), 마지막 201 수신 시각(가장 늦은 것). k6 Trend의 최솟값과 최댓값이다. 서버의 커밋 시각이 아니다.
- **0과 표본 없음**
  - 충돌이나 빈자리 부족이 실제로 0건이면 유효한 결과다. 그 응답시간과 관측 시각은 "표본 없음"으로 적는다.
  - 요약 수집 자체가 실패하면(요약 파일이 없음, 마지막 줄 `summary-complete`가 없음, 지표 키가 빠짐) 누락 지표를 0으로 채우지 않는다. 요약에 "요약 수집 실패"로 적고 3.4의 조건 미달로 본다.
  - 요약 자료에서 표본이 없는 Counter는 0으로 적는다. k6는 표본이 없는 지표를 요약 자료에 넣지 않는다고 본 것이다 `[추론]`. `dropped_iterations`도 버려진 반복이 있을 때만 생긴다.
- **요청별 기록**: 본 실행의 k6 CSV. 고른 좌석 번호와 요청 키는 CSV에 남지 않는다. 성공한 선점의 좌석과 요청 키는 DB에 남는다.

### 5.2 DB에서 읽는 것(애플리케이션 종료 뒤, `invariants.sql` 한 파일)

- **불변 조건**: `InvariantCheck`의 질의를 그대로 옮겼다. I1 (가)~(마), I2(한도 4), I4, I6, I8, I9, I10. 위반 행마다 `violation <이름>: …` 한 줄이고, 위반 건수는 그 줄 수다.
- **집계**(열차 1, 같은 스냅숏): 커밋된 선점 수(`holds`), `ACTIVE` 선점 수, 연결 행 수, 활성 연결 수, 범위 안의 활성 연결 수, 범위 밖의 연결 수, `expires_at` 폭(초, 참고값), 열차 2의 선점 수(참고값)
- **대조**
  - 커밋된 선점 수와 `hold_201`의 차이를 적는다. 차이의 원인은 요청 키를 대조하지 않으면 "미확정"으로 적는다. 타임아웃으로 확정하지 않는다.
- **매진 판정**: 열차 1에 커밋된 선점 수로 정한다. `hold_201`로 정하지 않는다.
  - 한 호차 패턴의 상한: 커밋된 선점 ≤ 25(ADR 0013 109행)
  - 한 호차 패턴의 매진: 커밋된 선점 25, 활성 연결 50, 범위 밖 연결 0
  - `insufficient`가 하나라도 있으면(A호차의 빈자리 0을 관측) 종료 뒤 DB가 위 매진 값과 같아야 한다.
  - `insufficient`가 0이면 매진 여부는 DB 값으로만 적는다.

### 5.3 SQL 실행 확인

- `invariants.sql`
  - `psql` 종료 코드 0
  - `invariants-done`(불변 조건 질의 끝)과 `tally-done`(집계 끝)이 각각 한 번, 이 순서로 있고 `tally-done`이 마지막 줄
  - 출력의 `range <값>`이 호출한 범위와 같음
  - 하나라도 어긋나면 "SQL 실패"다. 출력이 비었거나 표시가 없어도 위반 0으로 세지 않는다.
- `reset.sql`: 종료 코드 0, 마지막 줄 `reset-done`(커밋 뒤에만 나온다), 그 뒤 읽은 초기 상태가 3.3의 값과 같음. 하나라도 어긋나면 "SQL 실패"다.
- 두 파일 모두 첫 줄이 `\set ON_ERROR_STOP on`이고, 첫 문장이 DB 이름 확인(`seat_obs`가 아니면 이 파일 고유의 문구로 예외)이다. `reset.sql`은 이름 확인부터 좌석 삽입까지 한 트랜잭션이다.

### 5.4 멈추고 판정을 받는 것

스크립트가 그 자리에서 멈춘다. `seat_obs`를 초기화하지 않고 원자료를 남긴다. 해석하기 전에 보고한다.

- 불변 조건 위반(위반 행을 요약에 그대로 옮긴다)
- SQL 실패(5.3)
- `hold_unexpected` > 0
- `hold_201`이 커밋된 선점 수보다 큼
- 매진 관측과 DB 상태의 불일치: `insufficient`가 있는데 커밋된 선점 25·활성 연결 50·범위 밖 연결 0이 아님
- 한 호차 패턴의 커밋된 선점이 25를 넘음, 범위 밖 연결이 0이 아님
- 전체 패턴에서 빈자리 부족이 0이 아님
- 좌석 선택을 관측하지 못함: 성공한 조회가 0건(`get_200` = 0), 또는 조회는 됐는데 선점 요청과 빈자리 부족이 모두 0건
- 시작 전 확인, 초기화, 시작 뒤 확인, 요청 정리, 종료 확인의 실패

조건 미달(3.4)은 멈추지 않는다. 남은 패턴을 돌고 끝에 표시한다. 4.2의 거절 시험이 문구 없이 실패하거나 성공하는 것도 멈출 조건이다.

### 5.5 완료 판정

- 두 패턴 모두 3.4를 채우고, 불변 조건 위반 0이고, 5.4의 항목이 하나도 없으면 관측 완료다.
- 대조식이 모두 맞아도 5.4의 항목이 있으면 완료가 아니다. 원자료를 보존하고 판정을 요청한다.
- 위반 0은 `invariants.sql`이 5.3을 통과한 실행에서만 인정한다.
- 6절에는 `summary.txt`의 줄을 옮긴다. 원본은 고치지 않는다.

## 6. 결과

### 6.1 실행 기록

- **관측(결과로 쓰는 실행)**: `perf/results/20261210-134727-obs/`
  - 커밋 `d47ae1f`, 작업 트리 깨끗함. 2026-12-10 13:47:27~13:48:42
  - 두 패턴 모두 3.4를 채웠고 불변 조건 위반은 0, 5.4 항목은 없었다. 요약 끝 줄은 `completed: yes`다.
- **짧은 시험(통과 기록만)**: `perf/results/20261210-134424-obs-short/`
  - 커밋 `d47ae1f`. 두 패턴 모두 `select_started=20`, 3.4 충족, 위반 0, `completed: yes`
- **최초 실행(`9aab663`)**: `20261210-132619-obs-short/`, `20261210-133021-obs/`
  - 당시 판정인 "조건 미달"을 유지한다(3.5). 두 패턴 비교에 쓰지 않는다.
- 원자료는 모두 보존한다. `seat_obs`도 보존한다. 지울지는 소유자가 따로 정한다.

### 6.2 본 실행 요약(20261210-134727-obs)

| 항목 | 전체(all) | 한 호차(car-A) |
|---|---|---|
| 예정 / k6 반복 시작 / 좌석 선택 시작 / 초과 생략 | 400 / 401 / 400 / 1 | 400 / 401 / 400 / 1 |
| 끝난 반복 / `dropped_iterations` / 중단 / 예외 | 401 / 0 / 0 / 0 | 401 / 0 / 0 / 0 |
| 조회 200 / 조회 오류 | 400 / 0 | 400 / 0 |
| 빈자리 부족 | 0 | 375 |
| 선점 요청 | 400 | 25 |
| 선점 201 / 409 `SEAT_TAKEN` / 오류 / 예상 밖 | 400 / 0 / 0 / 0 | 25 / 0 / 0 / 0 |
| 대조식 0 · 1 · 2 | 성립 · 성립 · 성립 | 성립 · 성립 · 성립 |
| 조회 200 p50 / p95 / p99 / max (ms), 표본 | 2.5 / 3.0 / 4.5 / 7.5, 400 | 2.5 / 3.5 / 3.6 / 14.0, 400 |
| 선점 201 p50 / p95 / p99 / max (ms), 표본 | 8.5 / 10.5 / 12.5 / 30.8, 400 | 8.0 / 9.5 / 9.9 / 10.0, 25 |
| 선점 409 응답시간 | 표본 없음 | 표본 없음 |
| 첫 빈자리 부족 / 마지막 201 (클라이언트, 초) | 표본 없음 / 7.996 | 0.505 / 0.492 |
| DB 선점 / 활성 선점 / 연결 / 활성 연결 / 범위 밖 연결 | 400 / 400 / 800 / 800 / 0 | 25 / 25 / 50 / 50 / 0 |
| DB 선점 − `hold_201` | 0 | 0 |
| 불변 조건 위반 | 0 | 0 |

### 6.3 `summary.txt`의 줄(원문 그대로)

```
== pattern all (train 1 range all; warmup on train 2)
  restart: app pid 41716 java 25.0.4 log app-all.log | reset.sql exit 0, last line reset-done, seats train1=1000 train2=1000 holds=0 links=0 trains=2 | sessions named train-reservation=10, GET /trains/1 and /trains/2 availableSeats=1000, GET /trains/1/seats AVAILABLE=1000
  warmup 20261210-134727-all-warmup (train 2, all, 50/s x 8s, planned 400; reference only): k6 started=401 select_started=400 over_skipped=1 finished=401 dropped=0 get_200=400 get_error=0 insufficient=0 hold_total=400 201=400 409=0 hold_error=0 k6 interrupted=0
  main 20261210-134727-all-main (train 1, all, 50/s x 8s, k6 wall 8.3s)
    iterations: planned=400 k6 started=401 select_started=400 over_skipped=1 finished=401 interrupted(started-finished)=0 k6 interrupted=0 exceptions=0 dropped_iterations=0 k6 iterations=401
    get: total=400 200=400 error=0 (timeout=0 conn=0 5xx=0 non200=0 body=0)
    insufficient=0
    hold: total=400 201=400 409 SEAT_TAKEN=0 error=0 (5xx=0 timeout=0 conn=0 unexpected=0 [409 USER_LIMIT_EXCEEDED=0 409 other=0 400=0 404=0 422=0 other=0])
    identity 0: k6 started(401) = select_started(400) + over_skipped(1) = 401 -> holds
    identity 1: select_started(400) = get_error(0) + insufficient(0) + hold_total(400) = 400 -> holds
    identity 2: hold_total(400) = 201(400) + SEAT_TAKEN(0) + hold_error(0) = 400 -> holds (hold_error = 5xx+timeout+conn+unexpected = 0 -> holds)
    latency get 200: p50=2.5 p95=3.0 p99=4.5 max=7.5 n=400
    latency hold 201: p50=8.5 p95=10.5 p99=12.5 max=30.8 n=400
    latency hold 409 SEAT_TAKEN: 표본 없음(n=0)
    client-observed (from scenario start): first insufficient=표본 없음 last 201=7.996s
    sql: invariants.sql exit 0, invariants-done then tally-done (last line), range=all
    end: port 18080 free, pid 41716 ended, no java process with TrainReservationSpringApplication (3 observations 1s apart), train-reservation sessions on seat_obs = 0
    db: tally train=1 holds=400 holds_active=400 links=800 active_links=800 active_in_range=800 links_out_of_range=0 expires_span_s=7.975 train2_holds=400
    invariant violations: 0
    compare: committed holds - hold_201 = 0 (cause not determined unless request keys are matched) | n/a
    comparison conditions: met (select_started=planned, identity 0 holds, dropped 0, interrupted 0, identities hold, SQL exit 0 with both markers)

== pattern car-A (train 1 range car-A; warmup on train 2)
  restart: app pid 43852 java 25.0.4 log app-car-A.log | reset.sql exit 0, last line reset-done, seats train1=1000 train2=1000 holds=0 links=0 trains=2 | sessions named train-reservation=10, GET /trains/1 and /trains/2 availableSeats=1000, GET /trains/1/seats AVAILABLE=1000
  warmup 20261210-134727-car-A-warmup (train 2, all, 50/s x 8s, planned 400; reference only): k6 started=401 select_started=400 over_skipped=1 finished=401 dropped=0 get_200=400 get_error=0 insufficient=0 hold_total=400 201=400 409=0 hold_error=0 k6 interrupted=0
  main 20261210-134727-car-A-main (train 1, car-A, 50/s x 8s, k6 wall 8.3s)
    iterations: planned=400 k6 started=401 select_started=400 over_skipped=1 finished=401 interrupted(started-finished)=0 k6 interrupted=0 exceptions=0 dropped_iterations=0 k6 iterations=401
    get: total=400 200=400 error=0 (timeout=0 conn=0 5xx=0 non200=0 body=0)
    insufficient=375
    hold: total=25 201=25 409 SEAT_TAKEN=0 error=0 (5xx=0 timeout=0 conn=0 unexpected=0 [409 USER_LIMIT_EXCEEDED=0 409 other=0 400=0 404=0 422=0 other=0])
    identity 0: k6 started(401) = select_started(400) + over_skipped(1) = 401 -> holds
    identity 1: select_started(400) = get_error(0) + insufficient(375) + hold_total(25) = 400 -> holds
    identity 2: hold_total(25) = 201(25) + SEAT_TAKEN(0) + hold_error(0) = 25 -> holds (hold_error = 5xx+timeout+conn+unexpected = 0 -> holds)
    latency get 200: p50=2.5 p95=3.5 p99=3.6 max=14.0 n=400
    latency hold 201: p50=8.0 p95=9.5 p99=9.9 max=10.0 n=25
    latency hold 409 SEAT_TAKEN: 표본 없음(n=0)
    client-observed (from scenario start): first insufficient=0.505s last 201=0.492s
    sql: invariants.sql exit 0, invariants-done then tally-done (last line), range=car-A
    end: port 18080 free, pid 43852 ended, no java process with TrainReservationSpringApplication (3 observations 1s apart), train-reservation sessions on seat_obs = 0
    db: tally train=1 holds=25 holds_active=25 links=50 active_links=50 active_in_range=50 links_out_of_range=0 expires_span_s=0.475 train2_holds=400
    invariant violations: 0
    compare: committed holds - hold_201 = 0 (cause not determined unless request keys are matched) | car-A sold out in DB: yes (holds=25 active_links=50 links_out_of_range=0, cap 25)
    comparison conditions: met (select_started=planned, identity 0 holds, dropped 0, interrupted 0, identities hold, SQL exit 0 with both markers)

seat_obs: kept (not dropped by this script; dropping it is the owner's decision)
comparison conditions: met in both patterns
completed: yes  finished=2026-12-10 13:48:42
```

## 7. 해석과 한계

### 7.1 관측한 것

이번 조건에서 관측한 범위만 적는다.

- **전체(all)**: 좌석 선택 400회가 모두 선점 요청으로 이어졌고 400건 모두 201을 받았다.
  - 빈자리 부족은 0이다. 400 × 2 = 800석 < 1,000석이라 구조상 매진에 닿지 않는다는 2절의 예상과 같다.
- **한 호차(car-A)**: 선점 요청 25건이 모두 201을 받았다. 나머지 375회는 조회에서 범위 안의 빈자리가 부족해 선점을 보내지 않았다.
  - 마지막 201 수신은 0.492초, 첫 빈자리 부족 응답은 0.505초였다(클라이언트 관측 시각).
  - 종료 뒤 DB의 선점 25건, 활성 연결 50개, 범위 밖 연결 0개가 매진 판정을 뒷받침한다. 성공 25건은 ADR 0013의 상한(`50 ÷ 2`)과 같다.
- **좌석 충돌 응답**: 409 `SEAT_TAKEN`은 전체가 선점 요청 400건 가운데 0건, 한 호차가 25건 가운데 0건이다.
  - 이번 조건에서 두 패턴 모두 좌석 충돌 응답이 관측되지 않았다.
- **두 패턴 공통**
  - 예상 밖 응답(`hold_unexpected`)과 선점 오류는 0이다.
  - 커밋된 선점 수와 `hold_201`의 차이는 0이다.
  - 실행 뒤 불변 조건 위반은 0이다.

### 7.2 한계

- 한 호차 패턴의 성공 표본이 작다(25건). 그 응답시간 분포도 25건의 것이다.
- 씨앗을 고정하지 않았다. 같은 선택은 다시 나오지 않는다.
- 관측 시각은 클라이언트 기준이다. 서버의 커밋 시각이 아니다.
- 20ms는 예정된 좌석 선택 시작 간격이고, p99는 성공한 선점 POST의 응답시간이다. 이 값들로는 요청마다 조회부터 커밋까지의 구간이 겹쳤는지 알 수 없다. 충돌 응답이 0건인 이유는 정하지 않는다.
- `hold_201`과 커밋된 선점 수의 차이는 이번에 두 패턴 모두 0이었다. 원인을 따질 차이가 없었다.
- k6 `constant-arrival-rate`는 예정보다 1회 더 시작할 수 있다. 넘친 반복은 조회 전에 끝내고 따로 셌다(3.5). 최초 실행에서 예정 + 1번째 시작이 종료 경계에서 생겼다는 설명은 추론이다.
- 이 관측은 후속 조사 대상을 찾는 데 쓴다. Redis 도입 효과, 교착이 없다는 것, 처리 성능은 입증하지 않는다(ADR 0013 "관측과 그 해석").
