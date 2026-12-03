# 실험 5. 선점 생성이 목표 장면을 받아내는가 (지금 방식)

- 상태: 틀 작성(8-1). 결과는 8-2에서 채운다
- 날짜: 2026-12-03
- 기준: [ADR 0008](../adr/0008-concurrency-branch-and-measurement.md)의 "갈래의 목표"와 "8단계의 측정", [명세](../spec/reservation-core.md) 8절, 16절

1~6절은 측정 전에 정한 값이다. 측정 중에 바꾸지 않는다. 바꿔야 하면 멈추고 이 문서를 먼저 고친다. 7절은 8-1의 시험 실행 기록이고 결과로 쓰지 않는다. 8~9절은 8-2에서 채운다.

이 측정은 테스트가 아니라 절차다([작업 규칙](../../CLAUDE.md) 6절). 스크립트는 [`perf/`](../../perf)에 있다.

## 1. 질문

갈래의 목표 장면을 지금 방식(열차 재고 행의 비관적 락)이 받아내는가. 못 받아내면 얼마나, 어떤 모양으로 못 미치는가.

- 목표 장면: 좌석 1,000석인 열차 하나에 선점 요청이 초당 1,000건씩 60초 동안 온다. 요청마다 1석이고 사용자와 요청 키가 다르다.
- 받아냈다는 기준(ADR 0008):
  1. 정확히 1,000석이 팔리고 불변 조건이 지켜진다.
  2. 201과 409가 아닌 결과(서버 오류, 시간 초과, 연결 오류, 예상하지 않은 상태 코드)와 버려진 반복이 0이다.
  3. 성공과 거절 모두 p99가 1초 이하다.

## 2. 환경

수치는 이 기기에서 방식끼리 견주는 상대 비교다(ADR 0008 "감수한 것").

| 항목 | 값 | 확인 방법 |
|---|---|---|
| 기기 | AMD Ryzen 9 9950X3D, 메모리 64GB, Windows 11 | |
| Docker | Docker Desktop, WSL2 백엔드. 컨테이너가 쓸 수 있는 CPU 32개, 메모리 약 30GiB | `docker info` |
| 애플리케이션 | 호스트에서 `./gradlew :bootRun`(운영 클래스패스), JDK 25, 포트 18080 | |
| HikariCP | 7.1.0, 최대 풀 10(application.yaml), 커넥션 타임아웃 30초(기본값) | `HikariConfig` 바이트코드 |
| Tomcat | 최대 스레드 200, accept-count 100, 최대 연결 8,192(기본값) | `spring-boot-tomcat-4.2.0` 설정 메타데이터 |
| PostgreSQL | `postgres:18`(18.7), 측정용 컨테이너 `perf-pg`, 설정 기본값 | `select version()` |
| `fsync` / `synchronous_commit` | `on` / `on` | `pg_settings` |
| `wal_sync_method` | `fdatasync` | `pg_settings` |
| 그 밖의 설정 | `max_connections` 100, `shared_buffers` 128MB, `full_page_writes` on | `pg_settings` |
| 데이터 디렉터리 | `/var/lib/postgresql/18/docker`, 이름 붙인 볼륨 `perf-pg-data`(WSL2 가상 디스크의 ext4) | `pg_settings`, 컨테이너 안 `df -T` |
| PostgreSQL JDBC | 42.7.14 | `./gradlew dependencies` |
| 애플리케이션에서 DB까지의 왕복 시간 | 중앙값 약 0.50ms, p99 약 0.68~0.71ms | 아래 "왕복 시간" |
| 선점 생성 한 건의 DB 문장 수 | 성공 7개(BEGIN 포함), 매진 거절 6개(BEGIN 포함) | 아래 "왕복 횟수" |
| k6 | `grafana/k6:2.4.0`(digest `sha256:d41bb79cd8de5a7ad619b53570e3712633e8bff0937010a5c6c57a4747e7a276`). `host.docker.internal:18080`으로 애플리케이션에 닿는다 | |

### 왕복 시간

호스트에서 JDK 25로 PostgreSQL JDBC 42.7.14 jar를 클래스패스에 두고, 한 커넥션에서 준비된 문장 `select 1`을 200번 예열한 뒤 1,000번 보내 걸린 시간을 쟀다. 세 번 쟀다. 관찰 코드는 커밋하지 않았다.

| 회 | 중앙값 | p99 | 최솟값 | 최댓값 |
|---|---|---|---|---|
| 1 | 0.504ms | 0.711ms | 0.435ms | 0.778ms |
| 2 | 0.494ms | 0.678ms | 0.432ms | 0.919ms |
| 3 | 0.501ms | 0.680ms | 0.433ms | 0.847ms |

애플리케이션과 같은 자리(호스트)에서 같은 드라이버로 잰 값이다. 부하가 걸린 동안의 왕복 시간은 아니다.

### 왕복 횟수

측정용 DB 컨테이너를 같은 볼륨으로 `postgres -c log_statement=all`로 다시 만들고, 성공 한 건(열차 3)과 매진 거절 한 건(매진된 열차 1)을 보내 `docker logs`로 문장을 셌다. 센 뒤 설정 없이 다시 만들었다.

성공(201):

```
BEGIN
select ... from hold where user_id=$1 and request_key=$2
select ... from train where id=$1 for no key update        ← 락을 얻는다
insert into hold (...) values (...)
select coalesce(sum(seats),0) from hold where user_id=$1 and train_id=$2 and status in (...)
update train set available_seats=$1, ... where id=$4
COMMIT                                                    ← 락을 푼다. WAL을 디스크에 내려쓴다
```

매진 거절(409): 위의 앞 다섯 문장(BEGIN부터 합계 조회까지) 뒤에 `ROLLBACK`.

- 비관적 락(`PESSIMISTIC_WRITE`)은 `for no key update`로 나간다.
- 문장 수와 왕복 수는 다를 수 있다. PostgreSQL JDBC가 BEGIN을 첫 문장과 한 번에 보내면 왕복은 성공 6번, 매진 거절 5번이다. 로그로는 이것을 가를 수 없다(추론).
- 락을 쥔 동안의 왕복은 성공이 4번(insert, 합계, update, COMMIT)과 커밋의 디스크 대기, 매진 거절이 3번(insert, 합계, ROLLBACK)이다. ROLLBACK은 WAL 내려쓰기를 기다리지 않는다(추론).

### k6 요청별 기록의 시각

- `--out csv`의 `timestamp`는 응답이 끝난 시각이다. 열차 1의 행을 psql에서 3초 동안 잠근 채 요청 한 건을 보내, 스크립트가 잰 끝난 시각(`Date.now()`)과 CSV의 `timestamp`가 같은 밀리초인 것을 봤다(요청은 2.34초 걸렸다).
- 해상도는 `K6_CSV_TIME_FORMAT`으로 정한다. 기본값(`unix`)은 초 단위라서 쓸 수 없다. `unix_micro`(마이크로초)를 쓴다.
- 요청을 보낸 시각은 `timestamp`에서 `http_req_duration`을 빼서 구한다.

## 3. 고정 조건

### 데이터

`perf/reset.sql`이 반복마다 모든 행을 지우고 다시 넣는다. 열차를 만드는 API는 없으므로(명세 16절) SQL로 넣는다. 열차 ID는 반복마다 같다.

| 열차 ID | 좌석 | 쓰는 곳 |
|---|---|---|
| 1 | 1,000 | 목표 장면, 몰리지 않을 때 |
| 2 | 10,000,000 | 성공 경로의 한계(60초 동안 많아야 60,000석) |
| 3 | 10,000,000 | 예열(선점 생성) |
| 4 | 1,000 | 천장, 예열(잔여 좌석 조회) |

- 요청마다 1석이다. 사용자 ID는 `<RUN>-u-<반복 번호>`, 요청 키는 `<RUN>-k-<반복 번호>`라서 요청마다 다르다. 1인 한도(4석)에 걸리지 않는다.
- 만료 작업과 복구 작업은 끈다(명령줄 인자).

### k6 설정

앞으로 모든 방식에 같은 값을 쓴다.

| 항목 | 값 | 이유 |
|---|---|---|
| 부하 모델 | `constant-arrival-rate` | 열린 모델(ADR 0008) |
| 미리 만들어 두는 가상 사용자 | 10,000 | 200으로는 초당 1,000건의 박자를 맞추지 못했다(7절) |
| 최대 가상 사용자 | 10,000 | |
| 요청 타임아웃 | 60초(k6 기본값과 같다) | |
| 끝난 뒤 기다리는 시간(`gracefulStop`) | 90초 | 요청 타임아웃보다 길어야 끝 무렵의 요청이 중단이 아니라 타임아웃으로 잡힌다. k6 기본값은 30초다 |
| 응답 본문 | 버린다(`discardResponseBodies`) | |
| 기록 | `--out csv`, `K6_CSV_TIME_FORMAT=unix_micro` | 2절 |

- 가상 사용자 10,000개를 미리 만들면 k6 컨테이너의 메모리는 실행 동안 최대 약 2.5GiB였다(7절).

### 예열

애플리케이션을 띄울 때마다 측정 전에 한 번, `MODE=warmup`으로 초당 100건을 30초 보낸다. 선점 생성(열차 3)과 잔여 좌석 조회(열차 4)를 번갈아 보낸다. 기록하지 않는다.

## 4. 측정

모두 열린 모델이고 2절의 측정용 DB를 쓴다. 순서는 표의 순서다.

| 순서 | 측정 | 요청 | 열차 | 도착 | 반복 |
|---|---|---|---|---|---|
| 1 | 이 환경의 천장 | 잔여 좌석 조회 | 4 | 초당 1,000건부터 두 배씩, 단계마다 30초 | 실패하는 단계까지 |
| 2 | 몰리지 않을 때의 응답 시간 | 선점 생성 | 1 | 초당 100건, 60초 | 1번 |
| 3 | 성공 경로의 한계 | 선점 생성 | 2 | 초당 1,000건, 60초 | 1번 |
| 4 | 목표 장면 | 선점 생성 | 1 | 초당 1,000건, 60초 | 3번 |
| 5 | 기다림의 위치(표본) | 선점 생성 | 1 | 초당 1,000건, 60초 | 1번. 수치는 결과로 쓰지 않는다 |

- 천장의 단계는 따로 실행한다. 단계 사이에 처리 중인 요청 확인과 초기화를 한다.
- 천장에서 "보낸 수만큼 처리하지 못했다"는 아래 가운데 하나다. 그 단계에서 멈춘다.
  - 가운데 구간의 초당 200 응답 수가 보낸 수의 95%보다 적다.
  - 200이 아닌 결과나 버려진 반복이 하나라도 있다.
- 표본은 목표 장면 3번과 따로 한 번 더 돌려서 뜬다. 표본을 뜨는 일이 결과 수치에 끼지 않게 하기 위해서다.

## 5. 세는 방법

- 결과의 분류(k6 스크립트):
  - 201, 409: 선점 생성의 성공과 거절
  - 200: 잔여 좌석 조회의 성공
  - 서버 오류: 500 이상
  - 시간 초과: k6 요청 타임아웃(오류 코드 1050)
  - 연결 오류: 그 밖에 응답을 받지 못한 요청
  - 기타: 위에 들지 않는 상태 코드
  - 버려진 반복: k6의 `dropped_iterations`
- 응답 시간(p50, p95, p99)은 201, 409, 200 각각에 대해 그 실행의 요청 전체로 구한다. 목표의 셋째 기준(p99 1초)도 가운데 구간이 아니라 그 실행의 요청 전체로 판정한다.
- 초당 처리 수(가운데 구간)는 `perf/window.awk`로 구한다. 결과 종류마다 응답이 끝난 시각으로 줄 세워 앞 10%와 뒤 10%를 버리고, 가운데 80%의 건수를 그 시간 폭(90% 지점의 시각 − 10% 지점의 시각)으로 나눈다. 목표 장면의 성공 1,000건은 처음 몇 초에 몰리므로 시간으로 자르면 남는 것이 없어서 건수로 자른다.
- 매진까지 걸린 시간: 첫 요청을 보낸 시각부터 1,000번째 201 응답이 끝난 시각까지(`perf/window.awk`).
- 매진까지 걸린 시간의 서버 쪽 대조값: 선점 행에 생성 시각 열은 없다. 대신 `expires_at`이 "열차 행의 락을 얻은 뒤의 시계 + 선점 유지 시간(5분)"이므로, 열차 1의 첫 행부터 1,000번째 행까지의 `expires_at` 차이를 적는다(`perf/invariants.sql`의 마지막 줄). 첫 요청을 보낸 시각부터가 아니라 첫 확보부터 잰 값이라 k6 값보다 조금 짧다.
- 무효: 선점 행 수가 k6가 센 201 수보다 적으면 그 반복은 무효다. 넘치는 동안 생기는 오류는 무효가 아니라 결과다.

## 6. 실행 절차

Git Bash에서 저장소 루트를 기준으로 한다.

### 측정용 DB

```bash
docker run -d --name perf-pg \
  -e POSTGRES_USER=perf -e POSTGRES_PASSWORD=perf -e POSTGRES_DB=perf \
  -p 127.0.0.1:15432:5432 \
  -v perf-pg-data:/var/lib/postgresql \
  postgres:18
docker exec perf-pg psql -U perf -d perf -Atc "select name, setting from pg_settings where name in ('fsync','synchronous_commit')"
```

- 볼륨 이름은 `perf-pg-data`다. 컨테이너를 지울 때는 `docker rm -f perf-pg`로 지우고 `-v`는 쓰지 않는다. 볼륨은 지우지 않는다([작업 규칙](../../CLAUDE.md) 9절).
- 왕복 횟수를 다시 셀 때만 마지막 줄을 `postgres:18 -c log_statement=all`로 바꿔 만들고, 센 뒤 위 명령으로 다시 만든다.

### 애플리케이션

```bash
./gradlew :bootRun --args='--server.port=18080 --spring.datasource.url=jdbc:postgresql://localhost:15432/perf --spring.datasource.username=perf --spring.datasource.password=perf --reservation.expiration.enabled=false --reservation.recovery.enabled=false'
```

멈출 때는 로그의 `INFO <pid> ---`에 나온 PID로 `taskkill //PID <pid> //F`를 쓴다.

### 한 번의 실행

```bash
K6=grafana/k6:2.4.0@sha256:d41bb79cd8de5a7ad619b53570e3712633e8bff0937010a5c6c57a4747e7a276
OUT="$(pwd -W)/perf/results"

# 1. 처리 중인 요청 확인: 1초마다, 연속 3번 0이면 통과. 120초 안에 통과하지 못하면 그 반복은 무효다
z=0; for i in $(seq 1 120); do
  n=$(docker exec perf-pg psql -U perf -d perf -Atc "select count(*) from pg_stat_activity where application_name = 'PostgreSQL JDBC Driver' and state <> 'idle'")
  if [ "$n" = "0" ]; then z=$((z+1)); else z=0; fi
  [ $z -ge 3 ] && echo "drained after ${i}s" && break; sleep 1
done

# 2. 초기화(표준 입력을 넘기므로 -i가 필요하다)
docker exec -i perf-pg psql -U perf -d perf -q -v ON_ERROR_STOP=1 -f - < perf/reset.sql

# 3. 부하. MODE, TRAIN, RATE, DURATION, RUN은 4절의 표에 따른다
MSYS_NO_PATHCONV=1 docker run --rm -i --name perf-k6 -v "$OUT:/out" \
  -e K6_CSV_TIME_FORMAT=unix_micro \
  -e MODE=hold -e TRAIN=1 -e RATE=1000 -e DURATION=60s -e PRE=10000 -e RUN=target-1 \
  $K6 run -q --out csv=/out/target-1.csv - < perf/hold-creation.js

# 4. 불변 조건과 대조값
docker exec -i perf-pg psql -U perf -d perf -Atq < perf/invariants.sql

# 5. 가운데 구간과 매진까지 걸린 시간
gawk -F, -f perf/window.awk perf/results/target-1.csv
```

- 요청별 기록과 요약은 호스트 폴더 `perf/results/`에 나온다(컨테이너에 호스트 폴더를 붙인다). 이 폴더는 커밋하지 않는다(`perf/.gitignore`). 수치는 이 문서로 옮긴다.
- 예열은 3의 환경 변수를 `MODE=warmup -e RATE=100 -e DURATION=30s -e RUN=warmup`으로 바꾸고 `--out`을 뺀다. 천장은 `MODE=get -e TRAIN=4 -e DURATION=30s`로 한다.
- 4에서 `violation`으로 시작하는 줄이 나오면 불변 조건 위반이다.

### 기다림의 위치(표본)

4절의 5번 실행 동안 다른 터미널에서 1초마다 뜬다. 표본 스크립트 파일은 만들지 않는다.

```bash
for i in $(seq 1 60); do
  docker exec perf-pg psql -U perf -d perf -Atc "select now(), state, coalesce(wait_event_type,'-'), coalesce(wait_event,'-'), count(*) from pg_stat_activity where application_name = 'PostgreSQL JDBC Driver' group by 2,3,4"
  sleep 1
done > perf/results/sample.txt
```

해석에서는 "행 락을 기다리는 쪽"(`Lock/tuple`, `Lock/transactionid`)과 "락을 쥔 쪽이 무엇을 기다리는가"(`IO/WalSync`, `IO/WalWrite`, `Client/ClientRead`, 실행 중)를 나눠 적는다.

## 7. 8-1 시험 실행 (결과로 쓰지 않는다)

절차가 처음부터 끝까지 돌아가는지와 k6 설정을 확인하려고 목표 장면을 두 번 돌렸다. 둘 다 같은 애플리케이션 실행에서, 예열 뒤에 돌렸다.

| 항목 | 미리 만들어 둔 수 200 | 미리 만들어 둔 수 10,000 |
|---|---|---|
| 201 / 409 | 1,000 / 31,260 | 1,000 / 29,025 |
| 연결 오류 / 시간 초과 / 서버 오류 / 기타 | 18,341 / 100 / 0 / 0 | 29,876 / 100 / 0 / 0 |
| 버려진 반복 | 9,299 | 0 |
| 동시에 살아 있던 가상 사용자(최대) / 만들어진 수 | 8,294 / 8,311 | 7,089 / 10,000 |
| 201 p50 / p99 | 1,770.7ms / 3,349.1ms | 2,378.5ms / 4,453.8ms |
| 409 p50 / p99 | 17,728.0ms / 19,980.4ms | 11,708.6ms / 16,646.6ms |
| 매진까지(k6) / 서버 쪽 대조값 | 4.953초 / 4.869초 | 5.245초 / 5.204초 |
| 가운데 구간 201 / 409 | 초당 202.6 / 420.9 | 초당 193.4 / 412.4 |
| 불변 조건, 팔린 좌석 | 위반 없음, 1,000석 | 위반 없음, 1,000석 |
| k6 컨테이너 메모리(최대) | 약 2.2GiB | 약 2.5GiB |

- 미리 만들어 둔 수가 200이면, 처음 약 30초 동안 초당 약 300건씩 반복이 버려졌다. 만들어진 수(8,311)가 최대(10,000)에 닿지 않았으므로, 최대 수가 아니라 실행 도중 가상 사용자를 만드는 속도가 박자를 못 맞춘 것이다. 10,000을 미리 만들자 버려진 반복이 0이 됐다. 그래서 3절의 값을 10,000으로 정했다.
- 연결 오류는 모두 `dial: connection refused`였고, 시간 초과는 모두 끝 무렵(첫 요청 뒤 약 88초)에 한꺼번에 났다.
- 연결 오류가 처음 나온 시점(첫 요청을 보낸 시각부터)은 미리 만들어 둔 수 200에서 28.7초, 10,000에서 4.2초였다. 그 뒤로 거의 매초 났다. 10,000에서는 23~27초와 32초처럼 연결 오류가 0이고 보낸 요청이 모두 201 또는 409를 받은 초도 있었다.
- 연결이 어디에서 거절되는지(Tomcat의 연결 한도와 대기열, Docker Desktop의 포트 전달)는 모른다. 시점이 왜 두 실행에서 다른지도 모른다.
- 시험 실행 중 처리량이 6~7초 간격으로 꺼지는 구간을 봤다. 원인은 모른다. 커밋 전에 응답이 끝난 초마다 201과 409의 수를 다시 세어 보니, 꺼진 초는 200에서 28초(327건), 10,000에서 19초, 22초(240건), 28초(321건)였고 간격이 일정하다고는 확인하지 못했다. 8-2에서 같은 방법으로 다시 본다.
- 같은 열차를 반복마다 다시 넣은 뒤 `hold`의 조회는 인덱스를 썼다(`pg_stat_user_tables`: 순차 탐색 5, 인덱스 탐색 64,720).

## 8. 결과

8-2에서 채운다.

## 9. 해석

8-2에서 채운다. 아래를 적는다.

- 목표의 세 기준 각각에 대한 판정과 한계
- 성공 경로의 한계를 "왕복 횟수 × 왕복 시간 + 커밋 대기"로 설명해 본 결과
- 매진 뒤의 거절이 초당 몇 건 처리되는지
- 기다림의 위치: "행 락을 기다리는 쪽"과 "락을 쥔 쪽이 무엇을 기다리는가"
