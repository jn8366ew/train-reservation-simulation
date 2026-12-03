#!/usr/bin/env bash
# 실험 5(ADR 0008) 8단계의 측정 전체를 사람 손 없이 한 번에 돌린다.
# 사용(Git Bash, 저장소 루트): bash perf/run-all.sh
# 결과: perf/results/<시각>/summary.txt 하나에 모은다. 요청별 기록과 표본 파일도 같은 폴더에 두고 커밋하지 않는다.
#
# 순서: 시작 전 확인 -> 애플리케이션 시작 -> 예열 -> 천장 -> 몰리지 않을 때 -> 성공 경로의 한계 -> 목표 장면 3번 -> 표본용 실행
# 짧은 시험: 실행 길이(PERF_DURATION, PERF_STEP, PERF_WARMUP), 천장의 상한(PERF_CEIL_MAX), 가상 사용자 수(PERF_VUS)를 환경 변수로 바꿀 수 있다.
#   예: PERF_DURATION=5s PERF_STEP=5s PERF_WARMUP=5s PERF_CEIL_MAX=2000 PERF_VUS=200 bash perf/run-all.sh
#   본 측정과 다른 설정으로 제어 흐름과 결과 생성을 확인하는 시험이다. 대기 시간을 줄이거나 성능 합격을 보장하는 시험이 아니다.
#   가상 사용자가 적어도 실행 사이의 기다림은 생긴다(k6가 끝날 때 닫는 연결이 TIME_WAIT로 남는다).
# 표준 출력에는 진행 상황만 한 줄씩 찍고, 자세한 출력은 결과 폴더의 run.log와 app.log로 보낸다.
# 측정용 DB의 설정은 바꾸지 않는다. 설정은 읽어서 요약 파일에 적기만 한다.
# 측정용 DB 컨테이너와 볼륨은 지우지 않는다(작업 규칙 9절).
set -u

DUR=${PERF_DURATION:-60s}
STEP=${PERF_STEP:-30s}
WARM=${PERF_WARMUP:-30s}
CEIL_MAX=${PERF_CEIL_MAX:-128000}
# 가상 사용자 수(미리 만들어 두는 수와 최대 수). 본 측정의 값 2,000은 8-2의 합격 시험으로 정했다(실험 5 문서 3절).
VUS=${PERF_VUS:-2000}
# 실행 사이에 기다리는 기준: 18080의 TIME_WAIT(서버 쪽과 연결하는 쪽의 합)가 이 수보다 적어질 때까지, 최대 TW_MAX초.
TW_BELOW=100
TW_MAX=240
K6=grafana/k6:2.4.0@sha256:d41bb79cd8de5a7ad619b53570e3712633e8bff0937010a5c6c57a4747e7a276
PORT=18080
DB=perf-pg
VOL=perf-pg-data
JDBC_APP='PostgreSQL JDBC Driver'

cd "$(dirname "$0")/.." || exit 1
TS=$(date +%Y%m%d-%H%M%S)
RUNDIR=perf/results/$TS
mkdir -p "$RUNDIR"
RUNDIR_W=$(cd "$RUNDIR" && pwd -W)
SUM=$RUNDIR/summary.txt
LOG=$RUNDIR/run.log
APP_PID=""
GRADLE_PID=""
SAMPLER_PIDS=""
INVALID=""
FINAL="run-all: stopped (unexpected exit) - summary: $SUM"

say() { echo "[$(date +%H:%M:%S)] $*"; echo "[$(date +%H:%M:%S)] $*" >>"$LOG"; }
sum() { echo "$*" >>"$SUM"; }
pq() { docker exec "$DB" psql -U perf -d perf -Atq -c "$1" 2>>"$LOG"; }

stop_samplers() {
	for p in $SAMPLER_PIDS; do kill "$p" 2>/dev/null; done
	SAMPLER_PIDS=""
}

stop_app() {
	if [ -n "$APP_PID" ]; then
		taskkill //PID "$APP_PID" //F >>"$LOG" 2>&1
		APP_PID=""
	fi
	if [ -n "$GRADLE_PID" ]; then
		for _ in $(seq 1 20); do kill -0 "$GRADLE_PID" 2>/dev/null || break; sleep 1; done
		kill "$GRADLE_PID" 2>/dev/null
		GRADLE_PID=""
	fi
}

cleanup() {
	stop_samplers
	stop_app
	echo "$FINAL"
}

fail() {
	trap - INT TERM
	sum ""
	sum "STOPPED at: $1"
	sum "reason: $2"
	sum "completed: no"
	say "STOPPED at $1: $2"
	FINAL="run-all: stopped at $1 - summary: $SUM"
	exit 1
}

# 불변 조건 위반: 위반 행을 요약에 그대로 적고 멈춘다. 어긋난 데이터를 DB에 남기려고 초기화 SQL은 돌리지 않는다.
# 애플리케이션은 cleanup이 내린다. 측정용 DB 컨테이너와 볼륨은 그대로 둔다.
stop_violation() {
	trap - INT TERM
	sum ""
	sum "STOPPED at: $1"
	sum "invariant violation rows (perf/invariants.sql output, as returned):"
	grep '^violation' "$2" >>"$SUM"
	sum "불변 조건 위반으로 멈췄다. DB를 초기화하지 않았다"
	sum "completed: no"
	say "STOPPED at $1: invariant violation"
	FINAL="run-all: stopped at $1 - 불변 조건 위반으로 멈췄다. DB를 초기화하지 않았다 - summary: $SUM"
	exit 1
}

trap cleanup EXIT
trap 'fail interrupted "signal received"' INT TERM

listen_pid() {
	netstat -ano 2>/dev/null | awk -v p=":$PORT" '$2 ~ p"$" && $4 == "LISTENING" { print $5; exit }'
}

# 처리 중인 요청 확인: 1초마다, 연속 3번 0이면 통과. 120초 안에 통과하지 못하면 실패다(실험 5 문서 6절).
drain() {
	local z=0 n i
	for i in $(seq 1 120); do
		n=$(pq "select count(*) from pg_stat_activity where application_name = '$JDBC_APP' and state <> 'idle'")
		if [ "$n" = "0" ]; then z=$((z + 1)); else z=0; fi
		if [ $z -ge 3 ]; then echo "drained after ${i}s" >>"$LOG"; return 0; fi
		sleep 1
	done
	return 1
}

reset_data() {
	docker exec -i "$DB" psql -U perf -d perf -q -v ON_ERROR_STOP=1 -f - <perf/reset.sql >>"$LOG" 2>&1
}

# k6 한 번. 마지막 인자가 yes면 요청별 기록(CSV)을 남긴다.
k6run() {
	local run=$1 mode=$2 train=$3 rate=$4 dur=$5 csv=$6
	local out=()
	[ "$csv" = yes ] && out=(--out "csv=/out/$run.csv")
	echo "--- k6 $run mode=$mode train=$train rate=$rate duration=$dur" >>"$LOG"
	MSYS_NO_PATHCONV=1 docker run --rm -i --name perf-k6 -v "$RUNDIR_W:/out" \
		-e K6_CSV_TIME_FORMAT=unix_micro \
		-e MODE="$mode" -e TRAIN="$train" -e RATE="$rate" -e DURATION="$dur" -e PRE="$VUS" -e MAX="$VUS" -e RUN="$run" \
		"$K6" run -q "${out[@]}" - <perf/hold-creation.js >>"$LOG" 2>&1
}

# 18080의 TIME_WAIT 수(로컬 포트가 18080인 쪽과 원격 포트가 18080인 쪽의 합)
tw_count() {
	netstat -an 2>/dev/null | awk -v p=":$PORT" '($2 ~ p"$" || $3 ~ p"$") && $4 == "TIME_WAIT" { n++ } END { print n + 0 }'
}

# 실행 사이의 대기: TIME_WAIT가 TW_BELOW보다 적어질 때까지 5초마다 센다. TW_MAX초를 넘으면 멈춘다.
# TW_START(대기 시작 때의 수), TW_WAITED(기다린 초), TW_END(k6를 시작할 때의 수)를 남긴다.
wait_tw() {
	local n t=0
	n=$(tw_count); TW_START=$n
	while [ "$n" -ge "$TW_BELOW" ]; do
		[ "$t" -ge "$TW_MAX" ] && fail "$1" "TIME_WAIT on :$PORT still $n (>= $TW_BELOW) after ${TW_MAX}s"
		sleep 5; t=$((t + 5)); n=$(tw_count)
	done
	TW_WAITED=$t; TW_END=$n
	echo "time-wait before $1: start=$TW_START waited=${TW_WAITED}s at-start=$TW_END" >>"$LOG"
}

# 버려진 반복이 난 초(첫 요청을 보낸 시각부터). 없으면 빈 값.
dropped_at() {
	gawk -F, '
		NR == 1 { for (i = 1; i <= NF; i++) c[$i] = i; next }
		$c["metric_name"] == "http_req_duration" { s = $c["timestamp"] / 1e6 - $c["metric_value"] / 1000; if (fs == "" || s < fs) fs = s }
		$c["metric_name"] == "dropped_iterations" { t[++n] = $c["timestamp"] / 1e6 }
		END { for (i = 1; i <= n; i++) h[int(t[i] - fs)]++; m = asorti(h, k, "@ind_num_asc"); for (i = 1; i <= m; i++) printf "%s+%ds:%d", (i > 1 ? "," : ""), k[i], h[k[i]] }' "$1"
}

# 다음 정각 초까지 잔다.
sleep_tick() {
	local f
	f=$(date +%N)
	sleep "$(awk -v n="$f" 'BEGIN { printf "%.3f", 1 - n / 1e9 }')"
}

sampler_pg() {
	while :; do
		docker exec "$DB" psql -U perf -d perf -AtF'|' -c "select extract(epoch from clock_timestamp()), coalesce(state, '-'), coalesce(wait_event_type, '-'), coalesce(wait_event, '-'), count(*) from pg_stat_activity where application_name = '$JDBC_APP' group by 2, 3, 4" >>"$1" 2>/dev/null
		sleep_tick
	done
}

# 18080의 연결 수. L_: 서버 쪽(로컬 주소가 18080), R_: 18080으로 나가는 쪽. 상태별로 센다. 나가는 쪽의 TIME_WAIT는 동적 포트를 차지한다.
sampler_conn() {
	while :; do
		netstat -an 2>/dev/null | awk -v t="$(date +%s.%N)" -v p=":$PORT" '
			$2 ~ p"$" { c[$4]++ }
			$3 ~ p"$" { r[$4]++ }
			END { printf "%s", t; for (s in c) printf " L_%s=%d", s, c[s]; for (s in r) printf " R_%s=%d", s, r[s]; printf "\n" }' >>"$1"
		sleep_tick
	done
}

# 값 뽑기
kv() { grep -o "\b$1=[^ ]*" "$2" | head -1 | cut -d= -f2; }
pct() {
	local v
	v=$(grep "^dur_$1" "$2" | grep -oE "p(50|95|99)=[0-9.]+" | cut -d= -f2 | paste -sd/)
	echo "${v:-n/a}"
}
midrate() { grep -E "^$1 +n=" "$2" | grep -oE '= [0-9.]+/s' | grep -oE '[0-9.]+'; }
firstof() { grep -E "^$1 +n=" "$2" | grep -oE 'first=[0-9.]+s' | cut -d= -f2; }

# 측정 한 번: 처리 중인 요청 확인 -> 초기화 -> k6 -> 처리 중인 요청 확인 -> 불변 조건 -> 가운데 구간.
# 결과 한 줄을 $RUNDIR/runs.tsv에 남기고 LINE에 담는다.
measure() {
	local run=$1 mode=$2 train=$3 rate=$4 dur=$5
	drain || fail "$run" "requests still in progress after 120s before reset"
	reset_data || fail "$run" "reset.sql failed"
	wait_tw "$run"
	[ "$run" = sample ] && start_samplers
	k6run "$run" "$mode" "$train" "$rate" "$dur" yes || { stop_samplers; fail "$run" "k6 exited with an error (run.log)"; }
	stop_samplers
	if ! drain; then
		INVALID="$INVALID $run(not drained)"
		fail "$run" "requests still in progress 120s after k6 ended; repetition invalid"
	fi
	docker exec -i "$DB" psql -U perf -d perf -Atq <perf/invariants.sql >"$RUNDIR/$run-invariants.txt" 2>>"$LOG" || fail "$run" "invariants.sql failed"
	grep -q '^violation' "$RUNDIR/$run-invariants.txt" && stop_violation "$run" "$RUNDIR/$run-invariants.txt"
	gawk -F, -f perf/window.awk "$RUNDIR/$run.csv" >"$RUNDIR/$run-window.txt" 2>>"$LOG" || fail "$run" "window.awk failed"

	local s=$RUNDIR/$run-summary.txt w=$RUNDIR/$run-window.txt inv=$RUNDIR/$run-invariants.txt
	[ -f "$s" ] || fail "$run" "k6 summary file missing"
	R201=$(kv 201 "$s"); R409=$(kv 409 "$s"); R200=$(kv 200 "$s")
	R5XX=$(kv 5xx "$s"); RTO=$(kv timeout "$s"); RCONN=$(kv conn "$s"); ROTHER=$(kv other "$s"); RDROP=$(kv dropped "$s")
	BAD=$((R5XX + RTO + RCONN + ROTHER))
	VIOL=$(grep -c '^violation' "$inv")
	HOLDS=$(grep "^train $train:" "$inv" | grep -oE 'holds=[0-9]+' | cut -d= -f2)
	SOLD=$(grep "^train $train:" "$inv" | grep -oE 'sold=[0-9]+' | cut -d= -f2)
	SRVSELL=$(grep 'first-to-1000th' "$inv" | awk -F': ' '{ print $2 }')
	SELL=$(grep -oE 'sellout\([0-9]+th 201\)=[0-9.]+s' "$w" | cut -d= -f2)
	FCONN=$(firstof conn "$w")
	local valid=valid
	if [ "${HOLDS:-0}" -lt "${R201:-0}" ]; then valid=INVALID; INVALID="$INVALID $run(holds<201)"; fi
	local inv_s=ok
	[ "$VIOL" != 0 ] && inv_s="VIOLATION x$VIOL"
	# 버려진 반복이 하나라도 있으면 목표 부하를 전달하지 못한 것이다. 그 실행의 처리량과 응답 시간은 가상 사용자 수 제한 아래의 관측값이다(실험 5 문서 4절).
	local load="load delivered"
	[ "${RDROP:-0}" != 0 ] && load="LOAD NOT DELIVERED (dropped at $(dropped_at "$RUNDIR/$run.csv"); values observed under the ${VUS}-VU limit)"
	local tw="time-wait start=$TW_START waited=${TW_WAITED}s at-start=$TW_END"
	if [ "$mode" = get ]; then
		LINE="$run: 200=$R200 non200=$BAD (5xx=$R5XX timeout=$RTO conn=$RCONN other=$ROTHER) dropped=$RDROP | mid200=$(midrate 200 "$w")/s | 200 p50/p95/p99(ms)=$(pct 200 "$s") | conn first=${FCONN:--} | invariants=$inv_s | $valid | $load | $tw"
	else
		LINE="$run: 201=$R201 409=$R409 bad=$BAD (5xx=$R5XX timeout=$RTO conn=$RCONN other=$ROTHER) dropped=$RDROP | mid 201=$(midrate 201 "$w")/s 409=$(midrate 409 "$w")/s | 201 p50/p95/p99(ms)=$(pct 201 "$s") | 409 p50/p95/p99(ms)=$(pct 409 "$s") | sellout k6=${SELL:--} server=${SRVSELL:--} | conn first=${FCONN:--} | train$train holds=$HOLDS sold=$SOLD | invariants=$inv_s | $valid | $load | $tw"
	fi
	printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$run" "$R201" "$R409" "$BAD" "$RDROP" \
		"$(midrate 201 "$w")" "$(midrate 409 "$w")" "${SELL:-}" "$(pct 201 "$s")" "$(pct 409 "$s")" "$SOLD" "$VIOL" "$valid" "${FCONN:-}" >>"$RUNDIR/runs.tsv"
	echo "$LINE" >>"$LOG"
}

start_samplers() {
	sampler_pg "$RUNDIR/sample-pg.txt" &
	SAMPLER_PIDS="$SAMPLER_PIDS $!"
	sampler_conn "$RUNDIR/sample-conn.txt" &
	SAMPLER_PIDS="$SAMPLER_PIDS $!"
}

# 세 값의 중앙값(최솟값-최댓값)
stat3() {
	printf '%s\n' "$@" | grep -E '^[0-9.]+$' | sort -g | awk '{ a[NR] = $1 } END { if (NR == 0) print "n/a"; else printf "%s (%s-%s)", a[int((NR + 1) / 2)], a[1], a[NR] }'
}

# ---------------------------------------------------------------- 시작 전 확인
say "run-all start: results in $RUNDIR"
sum "experiment 5 run-all  started=$(date '+%Y-%m-%d %H:%M:%S')  commit=$(git rev-parse --short HEAD 2>/dev/null)"
sum "lengths: main=$DUR ceiling-step=$STEP warmup=$WARM ceiling-cap=$CEIL_MAX/s  k6=${K6%%@*}"
sum "k6 VUs: pre=$VUS max=$VUS  between runs: wait until TIME_WAIT on :$PORT (both sides) < $TW_BELOW, max ${TW_MAX}s  tomcat: maxKeepAliveRequests=100 (default, not set)"

docker info >/dev/null 2>&1 || fail preflight "Docker is not running"
if docker inspect perf-k6 >/dev/null 2>&1; then fail preflight "a container named perf-k6 already exists"; fi
state=$(docker inspect -f '{{.State.Running}}' "$DB" 2>/dev/null)
if [ -z "$state" ]; then
	say "creating $DB with volume $VOL"
	docker run -d --name "$DB" -e POSTGRES_USER=perf -e POSTGRES_PASSWORD=perf -e POSTGRES_DB=perf \
		-p 127.0.0.1:15432:5432 -v "$VOL:/var/lib/postgresql" postgres:18 >>"$LOG" 2>&1 || fail preflight "docker run $DB failed"
elif [ "$state" != true ]; then
	say "starting $DB"
	docker start "$DB" >>"$LOG" 2>&1 || fail preflight "docker start $DB failed"
fi
docker inspect -f '{{range .Mounts}}{{.Name}} {{end}}' "$DB" | grep -qw "$VOL" || fail preflight "$DB does not use volume $VOL"
for _ in $(seq 1 60); do docker exec "$DB" pg_isready -U perf -d perf >/dev/null 2>&1 && break; sleep 1; done
docker exec "$DB" pg_isready -U perf -d perf >/dev/null 2>&1 || fail preflight "$DB not ready within 60s"
SETTINGS=$(pq "select string_agg(name || '=' || setting, ' ' order by name) from pg_settings where name in ('fsync', 'synchronous_commit', 'wal_sync_method', 'log_statement', 'max_connections')")
sum "db: $(pq "select version()" | cut -d' ' -f1-2)  $SETTINGS"
echo "$SETTINGS" | grep -q 'fsync=on' || fail preflight "fsync is not on"
echo "$SETTINGS" | grep -q 'synchronous_commit=on' || fail preflight "synchronous_commit is not on"
echo "$SETTINGS" | grep -q 'log_statement=none' || fail preflight "log_statement is not none"
[ -z "$(listen_pid)" ] || fail preflight "port $PORT is already in use (pid $(listen_pid))"
say "preflight ok"

# ---------------------------------------------------------------- 애플리케이션
reset_data || fail app-start "reset.sql failed"
./gradlew :bootRun --args="--server.port=$PORT --spring.datasource.url=jdbc:postgresql://localhost:15432/perf --spring.datasource.username=perf --spring.datasource.password=perf --reservation.expiration.enabled=false --reservation.recovery.enabled=false" >"$RUNDIR/app.log" 2>&1 &
GRADLE_PID=$!
code=000
for _ in $(seq 1 240); do
	code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 2 "http://localhost:$PORT/trains/4")
	[ "$code" = 200 ] && break
	kill -0 "$GRADLE_PID" 2>/dev/null || fail app-start "bootRun exited (app.log)"
	sleep 1
done
[ "$code" = 200 ] || fail app-start "no 200 from GET /trains/4 within 240s"
APP_PID=$(listen_pid)
[ -n "$APP_PID" ] || fail app-start "cannot find the pid listening on $PORT"
say "app up (pid $APP_PID)"

# ---------------------------------------------------------------- 예열
wait_tw warmup
k6run warmup warmup 3 100 "$WARM" no || fail warmup "k6 exited with an error (run.log)"
say "warmup done"

# ---------------------------------------------------------------- 1. 천장
sum ""
sum "== 1. last passing and first failing step in this measurement setup (GET /trains/4, train 4, ${STEP} per step; a step fails on mid200 < 95% of rate, or any non-200, or any dropped)"
sum "note: at higher steps the requests per connection can reach 100 (maxKeepAliveRequests) and connections get replaced. Failures there include the path that opens and closes connections, not only the server's processing."
rate=1000
last_pass=none
while :; do
	measure "ceiling-$rate" get 4 "$rate" "$STEP"
	sum "$LINE"
	# 첫 단계(초당 1,000건)는 8-2 합격 시험과 같은 조건이다. 연결 오류나 버려진 반복이 하나라도 나오면 전체를 멈춘다.
	if [ "$rate" = 1000 ] && { [ "$RCONN" -gt 0 ] || [ "$RDROP" -gt 0 ]; }; then
		sum "ceiling-1000: 첫 단계에서 사전 검증 조건을 재현하지 못했다. 원인은 확인되지 않았다. (connection errors=$RCONN, dropped=$RDROP) Later steps and measurements were not run."
		fail ceiling-1000 "pre-check condition not reproduced at 1,000/s (connection errors=$RCONN, dropped=$RDROP)"
	fi
	mid=$(midrate 200 "$RUNDIR/ceiling-$rate-window.txt")
	if [ "$BAD" = 0 ] && [ "$RDROP" = 0 ] && awk -v m="${mid:-0}" -v r="$rate" 'BEGIN { exit !(m >= 0.95 * r) }'; then
		say "ceiling $rate/s passed (mid200=${mid}/s)"
		last_pass=$rate
		rate=$((rate * 2))
		if [ "$rate" -gt "$CEIL_MAX" ]; then sum "result: reached the cap ($CEIL_MAX/s) without a failing step; last passing step in this measurement setup $last_pass/s"; break; fi
	else
		# 실패 판정은 하나지만 이유는 나눠 적는다.
		why=""
		[ "$RDROP" -gt 0 ] && why="$why
  - dropped=$RDROP: scheduled iterations could not be started"
		[ "$RCONN" -gt 0 ] && why="$why
  - connection errors=$RCONN: the connection failed, so the HTTP handling of those requests was not confirmed"
		[ "$RTO" -gt 0 ] && why="$why
  - timeouts=$RTO: no response within the request timeout, so the HTTP handling of those requests was not confirmed"
		[ $((R5XX + ROTHER)) -gt 0 ] && why="$why
  - abnormal responses (5xx=$R5XX other=$ROTHER): a response came back but the handling result was a failure"
		awk -v m="${mid:-0}" -v r="$rate" 'BEGIN { exit !(m < 0.95 * r) }' && why="$why
  - mid200=${mid:-n/a}/s < 95% of $rate/s: the target success throughput was not met"
		say "ceiling $rate/s failed (mid200=${mid:-n/a}/s non200=$BAD dropped=$RDROP)"
		sum "result: last passing step in this measurement setup $last_pass/s; first failing step $rate/s. Reasons:$why"
		break
	fi
done

# ---------------------------------------------------------------- 2. 몰리지 않을 때
measure calm hold 1 100 "$DUR"
sum ""
sum "== 2. uncontended (train 1, 100/s, $DUR)"
sum "$LINE"
say "uncontended done"

# ---------------------------------------------------------------- 3. 성공 경로의 한계
# 넘치는 실행(성공 경로의 한계, 목표 장면, 표본용 실행)은 버려진 반복이 나와도 기록하고 다음 실행으로 넘어간다.
measure limit hold 2 1000 "$DUR"
sum ""
sum "note: in the overloaded runs (sections 3-5) dropped iterations are recorded and the script moves on. Their numbers are observations under the ${VUS}-VU limit."
sum "== 3. success-path limit (train 2, 1000/s, $DUR)"
sum "$LINE"
say "success-path limit done (mid201=$(midrate 201 "$RUNDIR/limit-window.txt")/s)"

# ---------------------------------------------------------------- 4. 목표 장면 3번
sum ""
sum "== 4. target scene (train 1, 1000/s, $DUR) x3"
for i in 1 2 3; do
	measure "target-$i" hold 1 1000 "$DUR"
	sum "$LINE"
	say "target-$i done (201=$R201 409=$R409 bad=$BAD dropped=$RDROP)"
done
T=$RUNDIR/runs.tsv
col() { grep '^target-' "$T" | cut -f"$1"; }
colp() { grep '^target-' "$T" | cut -f"$1" | cut -d/ -f"$2"; }
sum "median (min-max) of 3:"
sum "  mid 201/s=$(stat3 $(col 6))  mid 409/s=$(stat3 $(col 7))  sellout(s)=$(stat3 $(col 8 | tr -d s))"
sum "  201 p50=$(stat3 $(colp 9 1)) p95=$(stat3 $(colp 9 2)) p99=$(stat3 $(colp 9 3)) (ms)"
sum "  409 p50=$(stat3 $(colp 10 1)) p95=$(stat3 $(colp 10 2)) p99=$(stat3 $(colp 10 3)) (ms)"
sum "  non-201/409=$(stat3 $(col 4))  dropped=$(stat3 $(col 5))  conn first(s)=$(stat3 $(col 14 | tr -d s))"
c1v=$(grep '^target-' "$T" | awk -F'\t' '$2 == 1000 && $11 == 1000 && $12 == 0 { n++ } END { print (n == 3) ? "pass" : "fail" }')
c2v=$(grep '^target-' "$T" | awk -F'\t' '$4 == 0 && $5 == 0 { n++ } END { print (n == 3) ? "pass" : "fail" }')
c3v=$(grep '^target-' "$T" | awk -F'\t' '{ split($9, a, "/"); split($10, b, "/"); if (a[3] != "" && a[3] + 0 <= 1000 && b[3] != "" && b[3] + 0 <= 1000) n++ } END { print (n == 3) ? "pass" : "fail" }')
sum "criteria (all 3 runs): 1 exact 1,000 sold + invariants=$c1v  2 zero non-201/409 and dropped=$c2v  3 p99<=1s for 201 and 409=$c3v"

# ---------------------------------------------------------------- 5. 표본용 실행
measure sample hold 1 1000 "$DUR"
sum ""
sum "== 5. sample run (train 1, 1000/s, $DUR; pg_stat_activity and :$PORT connections every second; numbers not used as results)"
sum "$LINE"
gawk '
	function second(t) { return int(t) }
	ARGIND == 1 {
		if (FNR == 1) { n = split($0, h, ","); for (i = 1; i <= n; i++) col[h[i]] = i; next }
		split($0, f, ",")
		if (f[col["metric_name"]] != "http_req_duration") next
		e = f[col["timestamp"]] / 1e6
		s = e - f[col["metric_value"]] / 1000
		if (fs == "" || s < fs) fs = s
		st = f[col["status"]]
		if (st == "201" || st == "409") { ok[second(e)]++; if (second(e) > last) last = second(e) }
		if (st == "0" && f[col["error_code"]] != "1050" && (fc == "" || e < fc)) fc = e
		next
	}
	ARGIND == 2 {
		split($0, f, "|")
		sec = second(f[1]); key = f[2] " " f[3] "/" f[4]
		pg[sec] = pg[sec] key "=" f[5] " "
		if (!(sec in seen)) { seen[sec] = 1; ns++ }
		agg[key] += f[5]
		next
	}
	ARGIND == 3 { nc++; ct[nc] = $1; cl[nc] = $0; next }
	END {
		base = second(fs)
		if (fc != "") {
			printf "connection errors start at %.3fs after first send\n", fc - fs
			j = 0; for (i = 1; i <= nc; i++) if (ct[i] <= fc) j = i
			if (j > 0) printf "  :18080 connections at last sample before onset (%+.1fs): %s\n", ct[j] - fc, substr(cl[j], index(cl[j], " ") + 1)
			if (j < nc) printf "  :18080 connections at first sample after onset (%+.1fs): %s\n", ct[j + 1] - fc, substr(cl[j + 1], index(cl[j + 1], " ") + 1)
		} else print "no connection errors in the sample run"
		mx = 0; for (i = 1; i <= nc; i++) { split(cl[i], q, " "); for (k in q) if (q[k] ~ /^L_ESTABLISHED=/) { vv = substr(q[k], 15) + 0; if (vv > mx) mx = vv } }
		printf "max server-side ESTABLISHED on :18080 during run: %d\n", mx
		printf "wait events, average connections per sample (%d samples):\n", ns
		for (k in agg) printf "  %-40s %.2f\n", k, agg[k] / ns
		line = "201+409 per second by response end (from first send second): "
		m = 0
		for (t = base; t <= last; t++) { line = line (ok[t] + 0) " "; v[++m] = ok[t] + 0 }
		print line
		# 꺼진 초: 첫 초와 마지막 초를 뺀 구간의 중앙값의 절반보다 적은 초(이 스크립트가 정한 기준)
		k = 0; for (i = 2; i < m; i++) w[++k] = v[i]
		asort(w); med = (k > 0) ? w[int((k + 1) / 2)] : 0
		printf "dips (< 50%% of median %d/s, excluding first and last second):\n", med
		d = 0
		for (i = 2; i < m && d < 8; i++) if (v[i] < 0.5 * med) {
			t = base + i - 1; d++
			ev = (t in pg) ? pg[t] : (((t - 1) in pg) ? "(prev sec) " pg[t - 1] : "(no sample)")
			printf "  +%ds n=%d  %s\n", i - 1, v[i], ev
		}
		if (d == 0) print "  none"
	}' "$RUNDIR/sample.csv" "$RUNDIR/sample-pg.txt" "$RUNDIR/sample-conn.txt" >>"$SUM" 2>>"$LOG" || fail sample "sample analysis failed"
say "sample run done"

# ---------------------------------------------------------------- 끝
stop_app
sum ""
sum "invalid repetitions:${INVALID:- none}"
sum "completed: yes  finished=$(date '+%Y-%m-%d %H:%M:%S')"
FINAL="run-all: finished - summary: $SUM"
say "all done"
