#!/usr/bin/env bash
# 실험 12(14단계, ADR 0014)의 실행 묶음을 돌린다. 조건, 판정, 멈춤 규칙은 실험 12 문서 1~5절에 있다. 값은 아래에 고정하고 환경 변수로 받지 않는다.
# 사용(저장소 루트, PowerShell에서는 & 'C:\Program Files\Git\bin\bash.exe' perf/hot/run.sh <묶음> [인자]):
#   short            짧은 시험 둘(인기 집단 초당 100회 본 실행 10초, 초당 1,000회 본 실행 30초). 결과로 쓰지 않는다. 작업 트리가 깨끗하지 않아도 돈다.
#   explore          탐색 [0, 125, 250, 500, 1000, 0]. 끝에 L 선정 규칙(3.3)으로 고른 L을 낸다. L은 소유자가 확정한다.
#   repro <L>        재현 [0, L, 0, L, 0, L]. 끝에 판정(5.2)을 낸다.
#   control <재현 폴더>  대조 [C, C, C]. 재현 폴더의 판정이 뚜렷한 영향일 때만 돈다. 끝에 대조 해석(5.3)을 낸다.
#   sample <L>       표본용 [0, L]. HikariCP debug 로그와 pg_stat_activity 1초 표본을 켠다. 판정에 쓰지 않는다.
#   short 밖의 묶음은 작업 트리가 깨끗해야 돈다. 인자 확인은 가장 먼저 한다. Docker, psql, 애플리케이션보다 앞이다.
# 측정 장치: k6는 Windows에서 직접 실행한다(v2.4.0, PATH). DB는 기존 perf-pg 컨테이너 안의 seat_hot이다.
#   perf-pg와 seat_hot을 만들지 않는다. 없으면 멈춘다. seat_hot의 첫 준비는 소유자가 실험 12 문서 4.1대로 한다.
#   perf DB와 seat_obs DB에는 연결하지 않는다. 관리용 postgres DB는 seat_hot이 있는지 보는 데만 쓴다. DB 설정은 읽기만 한다.
# 실행 하나: 세션 없음 확인 -> reset.sql -> 애플리케이션 시작과 확인 -> 열차 2 준비 선점 -> 예열(열차 2, 30초) -> 열차 1 준비 선점과 확인
#   -> 본 실행(열차 1, k6 한 번에 일반 집단과 인기/대조 집단) -> 요청 정리 -> 애플리케이션 종료와 종료 확인 -> invariants.sql -> 집계
# 즉시 중단(5.5, 그 자리에서 멈추고 DB를 초기화하지 않는다): 불변 조건 위반, SQL 실패, 예열·본 실행 인기 집단의 201, 대조 집단의 201·409,
#   측정 불성립(부하 도구 실행 불가, 원자료·집계 실패, 애플리케이션 종료 확인 실패)
# 조건 미달(3.6): k6 종료 코드 ≠ 0, 인기/대조 집단의 요청 시작 ≠ 예정, 중단된 반복, 열차 1의 A1~A8이 준비 사용자의 활성 연결이 아님.
#   그 자리에서 같은 조건으로 한 번 다시 돈다(원자료는 a1, 다시 돈 것은 a2). 다시 미달이면 멈춘다. 짧은 시험은 다시 돌지 않고 멈춘다.
#   즉시 중단과 함께 성립하면 즉시 중단을 따른다.
# 결과: perf/results/<시각>-hot-<묶음>/ (summary.txt, runs.tsv, judgment.txt, 실행마다 k6 출력·요약·SQL 출력·앱 로그). 커밋하지 않는다.
# 컨테이너와 볼륨을 만들거나 지우지 않는다(작업 규칙 9절).
# 본문 전체를 함수로 감싼다. bash는 스크립트를 읽어 가며 실행하므로, 도는 중에 파일이 바뀌면 그 실행이 깨진다. 함수는 호출 전에 끝까지 읽힌다.
main() {
set -u

# ---------------------------------------------------------------- 인자 확인(가장 먼저)
usage() {
	echo "usage: bash perf/hot/run.sh <short | explore | repro <L> | control <repro result dir> | sample <L>>  (L: 125, 250, 500, 1000)" >&2
	exit 2
}
[ $# -ge 1 ] || usage
BUNDLE=$1
L=""; REPRO_DIR=""; REPRO_REP=""; REPRO_BASE=""
valid_l() { case "$1" in 125|250|500|1000) return 0 ;; *) return 1 ;; esac; }
case "$BUNDLE" in
	short|explore) [ $# -eq 1 ] || usage ;;
	repro|sample) [ $# -eq 2 ] || usage; L=$2; valid_l "$L" || usage ;;
	control)
		[ $# -eq 2 ] || usage
		REPRO_DIR=${2%/}
		[ -f "$REPRO_DIR/judgment.txt" ] || { echo "control: $REPRO_DIR/judgment.txt not found (give the result folder of a finished repro bundle)" >&2; exit 2; }
		jl=$(tr -d '\r' <"$REPRO_DIR/judgment.txt" | grep '^JUDGE mode=repro ' | tail -1)
		[ -n "$jl" ] || { echo "control: no 'JUDGE mode=repro' line in $REPRO_DIR/judgment.txt" >&2; exit 2; }
		jv() { echo "$jl" | grep -oE "(^| )$1=[^ ]+" | sed 's/^ //' | cut -d= -f2; }
		[ "$(jv verdict)" = clear-impact ] || { echo "control: the repro verdict is '$(jv verdict)'; the control runs only after clear-impact (experiment 12 3.3)" >&2; exit 2; }
		L=$(jv L); REPRO_REP=$(jv reproduced); REPRO_BASE=$(jv base_p99)
		valid_l "$L" || { echo "control: L in $REPRO_DIR/judgment.txt is '$L'" >&2; exit 2; }
		;;
	*) usage ;;
esac

# ---------------------------------------------------------------- 고정값(실험 12 3절)
K6_VERSION=v2.4.0
GEN_RATE=15
MAIN_S=60
WARM_S=30
WARM_HOT=100
WIN_FROM=5
WIN_TO=55
# k6 가상 사용자. 일반 집단: 초당 15회 × 요청 타임아웃 60초 = 900개가 동시에 걸려도 모자라지 않게 최대 1,000.
# 인기·대조 집단: 실험 7에서 초당 1,000회를 버리지 않고 보낸 값(미리 만드는 수 = 최대 = 2,000). 상한 도달은 짧은 시험에서 본다.
GEN_PRE=100
GEN_MAX=1000
HOT_PRE=2000
HOT_MAX=2000
PORT=18080
DB=perf-pg
VOL=perf-pg-data
HOTDB=seat_hot
JDBC_APP='train-reservation'
APP_MAIN='TrainReservationSpringApplication'
FLYWAY_EXPECTED='1:t 2:t 3:t 4:t 5:t 6:t'
HIKARI_PERIOD_MS=1000

# 실행 목록: 이름:단계(R):집단(hot|ctl):본 실행 초:표본(yes|no)
case "$BUNDLE" in
	short) RUNS="s1:100:hot:10:no s2:1000:hot:30:no" ;;
	explore) RUNS="e1:0:hot:60:no e2:125:hot:60:no e3:250:hot:60:no e4:500:hot:60:no e5:1000:hot:60:no e6:0:hot:60:no" ;;
	repro) RUNS="r1:0:hot:60:no r2:$L:hot:60:no r3:0:hot:60:no r4:$L:hot:60:no r5:0:hot:60:no r6:$L:hot:60:no" ;;
	control) RUNS="c1:$L:ctl:60:no c2:$L:ctl:60:no c3:$L:ctl:60:no" ;;
	sample) RUNS="p1:0:hot:60:yes p2:$L:hot:60:yes" ;;
esac

cd "$(dirname "$0")/../.." || exit 1
TS=$(date +%Y%m%d-%H%M%S)
RUNDIR=perf/results/$TS-hot-$BUNDLE
[ -n "$L" ] && [ "$BUNDLE" != control ] && RUNDIR=$RUNDIR-$L
mkdir -p "$RUNDIR"
SUM=$RUNDIR/summary.txt
LOG=$RUNDIR/run.log
TSV=$RUNDIR/runs.tsv
APPLOG=$RUNDIR/app.log
APP_PID=""
GRADLE_PID=""
SAMPLER_PIDS=""
FINAL="hot/run: stopped (unexpected exit) - summary: $SUM"

say() { echo "[$(date +%H:%M:%S)] $*"; echo "[$(date +%H:%M:%S)] $*" >>"$LOG"; }
sum() { echo "$*" >>"$SUM"; }
# seat_hot에 SQL 한 문장. 실패는 0이 아닌 값으로 돌아온다. 부르는 쪽이 종료 코드를 본다.
pq() { MSYS_NO_PATHCONV=1 docker exec "$DB" psql -X -U perf -d "$HOTDB" -At -v ON_ERROR_STOP=1 -c "$1" 2>>"$LOG" | tr -d '\r'; return "${PIPESTATUS[0]}"; }
pq_admin() { MSYS_NO_PATHCONV=1 docker exec "$DB" psql -X -U perf -d postgres -At -v ON_ERROR_STOP=1 -c "$1" 2>>"$LOG" | tr -d '\r'; return "${PIPESTATUS[0]}"; }
isint() { [[ "$1" =~ ^[0-9]+$ ]]; }

stop_samplers() {
	local p
	for p in $SAMPLER_PIDS; do kill "$p" 2>/dev/null; wait "$p" 2>/dev/null; done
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

# 즉시 중단 또는 두 번째 조건 미달. 그 자리에서 멈추고 seat_hot을 초기화하지 않는다.
fail() {
	trap - INT TERM
	stop_samplers
	sum ""
	sum "STOPPED at: $1"
	sum "reason: $2"
	sum "seat_hot is left as it was at the stop (no reset after it); perf, seat_obs, perf-pg and volume $VOL were not touched by this script"
	sum "completed: no"
	say "STOPPED at $1: $2"
	FINAL="hot/run: stopped at $1 - summary: $SUM"
	exit 1
}

trap cleanup EXIT
trap 'fail interrupted "signal received"' INT TERM

listen_pid() {
	netstat -ano 2>/dev/null | awk -v p=":$PORT" '$2 ~ p"$" && $4 == "LISTENING" { print $5; exit }'
}

app_sessions() {
	local n
	n=$(pq "select count(*) from pg_stat_activity where datname = '$HOTDB' and application_name = '$JDBC_APP'") || return 1
	isint "$n" || return 1
	echo "$n"
}

# 처리 중인 요청 확인: 1초마다, 연속 3번 0이면 통과. 120초 안에 통과하지 못하면 실패다.
drain() {
	local z=0 n i
	for i in $(seq 1 120); do
		n=$(pq "select count(*) from pg_stat_activity where datname = '$HOTDB' and application_name = '$JDBC_APP' and state <> 'idle'") || return 1
		if [ "$n" = "0" ]; then z=$((z + 1)); else z=0; fi
		if [ $z -ge 3 ]; then echo "drained after ${i}s" >>"$LOG"; return 0; fi
		sleep 1
	done
	return 1
}

# 애플리케이션 종료 확인(실험 11과 같다). 실패는 즉시 중단(5.5 측정 불성립)이다.
end_check() {
	local label=$1 pid=$2 i lp out n=""
	for i in 1 2 3; do
		[ "$i" -gt 1 ] && sleep 1
		lp=$(listen_pid)
		[ -z "$lp" ] || fail "$label" "application shutdown not confirmed: port $PORT is still listening after the stop (pid $lp)"
		if [ -n "$pid" ] && tasklist //FI "PID eq $pid" //NH 2>/dev/null | grep -qw "$pid"; then
			fail "$label" "application shutdown not confirmed: pid $pid is still running"
		fi
		out=$(powershell.exe -NoProfile -NonInteractive -Command "\$n = @(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" -ErrorAction Stop | Where-Object { \$_.CommandLine -like '*$APP_MAIN*' }).Count; 'count=' + \$n" 2>/dev/null | tr -d '\r')
		[[ "$out" =~ ^count=[0-9]+$ ]] || fail "$label" "application shutdown not confirmed: could not read the java process list (output: ${out:-none})"
		[ "$out" = count=0 ] || fail "$label" "application shutdown not confirmed: a java process with $APP_MAIN is still running (${out#count=})"
	done
	for _ in $(seq 1 30); do
		n=$(app_sessions) || fail "$label" "application shutdown not confirmed: could not count $JDBC_APP sessions on $HOTDB"
		[ "$n" = 0 ] && break
		sleep 1
	done
	[ "$n" = 0 ] || fail "$label" "application shutdown not confirmed: $n session(s) named $JDBC_APP still on $HOTDB 30s after the stop"
	ENDCHK="port $PORT free, pid ${pid:-?} ended, no java process with $APP_MAIN (3 observations 1s apart), $JDBC_APP sessions on $HOTDB = 0"
}

reset_data() {
	local label=$1 out=$RUNDIR/$1-reset.txt rc last state
	MSYS_NO_PATHCONV=1 docker exec -i "$DB" psql -X -U perf -d "$HOTDB" -q -v ON_ERROR_STOP=1 -f - <perf/hot/reset.sql >"$out" 2>&1
	rc=$?
	last=$(tr -d '\r' <"$out" | sed '/^$/d' | tail -1)
	[ "$rc" = 0 ] || fail "$label" "SQL failure: reset.sql exited $rc ($(basename "$out"): ${last:-no output})"
	[ "$last" = reset-done ] || fail "$label" "SQL failure: reset.sql exited 0 but its last line is '${last:-none}', not reset-done"
	state=$(pq "select (select count(*) from seat where train_id = 1) || ' ' || (select count(*) from seat where train_id = 2) || ' ' || (select count(*) from hold) || ' ' || (select count(*) from hold_seat) || ' ' || (select count(*) from train)") || fail "$label" "SQL failure: could not read the state after reset.sql"
	[ "$state" = "1000 1000 0 0 2" ] || fail "$label" "state after reset.sql is '$state' (seats train1, seats train2, holds, links, trains), expected '1000 1000 0 0 2'"
	RESETCHK="reset.sql exit 0, reset-done, seats 1000/1000, holds 0, links 0, trains 2"
}

# invariants.sql: 종료 코드 0, invariants-done 한 번, tally-done 한 번, 그 순서, tally-done이 마지막 줄. 어긋나면 SQL 실패(즉시 중단).
sql_check() {
	local label=$1 out=$RUNDIR/$1-invariants.txt rc li lt last txt
	MSYS_NO_PATHCONV=1 docker exec -i "$DB" psql -X -U perf -d "$HOTDB" -q -v ON_ERROR_STOP=1 -f - <perf/hot/invariants.sql >"$out" 2>&1
	rc=$?
	txt=$(tr -d '\r' <"$out")
	[ "$rc" = 0 ] || fail "$label" "SQL failure: invariants.sql exited $rc ($(basename "$out"): $(echo "$txt" | sed '/^$/d' | tail -1))"
	[ "$(echo "$txt" | grep -c '^invariants-done$')" = 1 ] || fail "$label" "SQL failure: invariants-done does not appear exactly once"
	[ "$(echo "$txt" | grep -c '^tally-done$')" = 1 ] || fail "$label" "SQL failure: tally-done does not appear exactly once"
	li=$(echo "$txt" | grep -n '^invariants-done$' | cut -d: -f1)
	lt=$(echo "$txt" | grep -n '^tally-done$' | cut -d: -f1)
	[ "$li" -lt "$lt" ] || fail "$label" "SQL failure: tally-done comes before invariants-done"
	last=$(echo "$txt" | sed '/^$/d' | tail -1)
	[ "$last" = tally-done ] || fail "$label" "SQL failure: the last line is '$last', not tally-done"
	VIOL=$(echo "$txt" | head -n "$li" | grep -c '^violation ')
	VIOL_ROWS=$(echo "$txt" | head -n "$li" | grep '^violation ')
	TALLY=$(echo "$txt" | grep '^tally ')
	[ -n "$TALLY" ] || fail "$label" "SQL failure: no tally line in $(basename "$out")"
	if [ "$VIOL" != 0 ]; then
		sum "  invariant violations: $VIOL (rows below, as returned by invariants.sql; file $(basename "$out"))"
		echo "$VIOL_ROWS" | sed 's/^/    /' >>"$SUM"
		fail "$label" "invariant violation ($VIOL rows); seat_hot kept as it is"
	fi
}
tv() { echo "$TALLY" | grep -oE "(^| )$1=[^ ]+" | cut -d= -f2; }

APP_ARGS="--server.port=$PORT --spring.datasource.url=jdbc:postgresql://localhost:15432/$HOTDB --spring.datasource.username=perf --spring.datasource.password=perf --reservation.expiration.enabled=false --reservation.recovery.enabled=false"
# 애플리케이션 시작. $2가 yes면 표본용 진단 설정(HikariPool debug 로그, 정리 작업 주기 1초)으로 띄운다(1차 표본용 실행과 같은 방법).
# 진단 설정이 아니면 JAVA_TOOL_OPTIONS를 걸지 않는다(터미널에 남은 값도 지운다).
start_app() {
	local label=$1 diag=$2 code=000
	APPLOG=$RUNDIR/$label-app.log
	for _ in $(seq 1 60); do [ -z "$(listen_pid)" ] && break; sleep 1; done
	[ -z "$(listen_pid)" ] || fail "$label" "port $PORT is still in use (pid $(listen_pid))"
	if [ "$diag" = yes ]; then
		JAVA_TOOL_OPTIONS="-Dcom.zaxxer.hikari.housekeeping.periodMs=$HIKARI_PERIOD_MS" ./gradlew :bootRun --args="$APP_ARGS --logging.level.com.zaxxer.hikari.pool.HikariPool=debug" >"$APPLOG" 2>&1 &
	else
		env -u JAVA_TOOL_OPTIONS ./gradlew :bootRun --args="$APP_ARGS" >"$APPLOG" 2>&1 &
	fi
	GRADLE_PID=$!
	for _ in $(seq 1 240); do
		code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 2 "http://127.0.0.1:$PORT/trains/1")
		[ "$code" = 200 ] && break
		kill -0 "$GRADLE_PID" 2>/dev/null || fail "$label" "bootRun exited ($APPLOG)"
		sleep 1
	done
	[ "$code" = 200 ] || fail "$label" "no 200 from GET /trains/1 within 240s"
	APP_PID=$(listen_pid)
	[ -n "$APP_PID" ] || fail "$label" "cannot find the pid listening on $PORT"
	JAVA_VER=$(grep -m1 -oE 'using Java [0-9.]+' "$APPLOG" | cut -d' ' -f3)
	say "$label app up (pid $APP_PID, java ${JAVA_VER:-?}, hikari diagnostics=$diag)"
}

app_checks() {
	local label=$1 n t body got
	n=$(app_sessions) || fail "$label" "could not count $JDBC_APP sessions after the start"
	[ "$n" -ge 1 ] || fail "$label" "no DB session named $JDBC_APP on $HOTDB after the start; drain and the end check would not see the application"
	for t in 1 2; do
		body=$(curl -s --max-time 5 "http://127.0.0.1:$PORT/trains/$t")
		got=$(echo "$body" | grep -oE '"availableSeats":-?[0-9]+' | cut -d: -f2)
		[ "$got" = 1000 ] || fail "$label" "GET /trains/$t returned '${body:-nothing}', expected availableSeats=1000"
	done
	APPCHK="sessions named $JDBC_APP=$n, GET /trains/1 and /trains/2 availableSeats=1000"
}

# 준비 선점: 준비 사용자 둘이 A1~A4, A5~A8을 잡는다(1인 한도 4석). 사용자 ID에 '-prep-'가 들어간다(invariants.sql이 이것으로 고른다).
# 응답 코드를 PREP_CODES에 담는다. 판단은 부르는 쪽이 한다.
prep_holds() {
	local run=$1 train=$2 c1 c2
	c1=$(curl -s -o "$RUNDIR/$run-prep$train-1.txt" -w '%{http_code}' --max-time 30 -X POST "http://127.0.0.1:$PORT/trains/$train/holds" \
		-H 'Content-Type: application/json' -H "X-User-Id: u-$run-prep-$train-1" -H "Idempotency-Key: k-$run-prep-$train-1" \
		-d '{"seats":["A1","A2","A3","A4"]}')
	c2=$(curl -s -o "$RUNDIR/$run-prep$train-2.txt" -w '%{http_code}' --max-time 30 -X POST "http://127.0.0.1:$PORT/trains/$train/holds" \
		-H 'Content-Type: application/json' -H "X-User-Id: u-$run-prep-$train-2" -H "Idempotency-Key: k-$run-prep-$train-2" \
		-d '{"seats":["A5","A6","A7","A8"]}')
	PREP_CODES="$c1 $c2"
}

# 열차 1의 A1~A8 가운데 준비 사용자의 활성 연결이 있는 좌석 수. 읽지 못하면 실패(0으로 읽지 않는다).
prep_seats_train1() {
	local n
	n=$(pq "select count(distinct s.id) from hold_seat hs join hold h on h.id = hs.hold_id join seat s on s.id = hs.seat_id where s.train_id = 1 and s.car = 'A' and s.no between 1 and 8 and hs.active and h.user_id like '%-prep-%'") || return 1
	isint "$n" || return 1
	echo "$n"
}

# k6 한 번. 인자: 실행 ID, 구분(w|m), 열차, 인기/대조 집단, 초당 요청 수, 초. 종료 코드를 K6_RC에 담는다(판단은 부르는 쪽).
k6run() {
	local run=$1 phase=$2 train=$3 group=$4 rate=$5 secs=$6
	echo "--- k6 $run-$phase train=$train gen=${GEN_RATE}/s $group=${rate}/s ${secs}s" >>"$LOG"
	MSYS_NO_PATHCONV=1 BASE="http://127.0.0.1:$PORT" OUT="$RUNDIR" RUN="$run" PHASE="$phase" TRAIN="$train" \
		GEN_RATE="$GEN_RATE" HOT_RATE="$rate" HOT_GROUP="$group" DURATION_S="$secs" \
		GEN_PRE="$GEN_PRE" GEN_MAX="$GEN_MAX" HOT_PRE="$HOT_PRE" HOT_MAX="$HOT_MAX" \
		"$K6_EXE" run --no-color perf/hot/load.js >"$RUNDIR/$run-$phase-k6.log" 2>&1
	K6_RC=$?
}

# 요약 파일에서 값 하나. 없으면 빈 값.
sv() { tr -d '\r' <"$2" | grep -oE "(^| )$1=[^ ]+" | head -1 | sed 's/^ //' | cut -d= -f2; }

GKEYS="iter_started iter_finished iter_exception over_skipped req_started r201 r409_seat_taken r400_invalid_seats other other_409 other_400 other_timeout other_conn other_5xx other_status dropped"
# 요약을 읽어 <g>_<키>를 V_<g>_<키>에 담는다. 파일이 없거나 summary-complete가 없거나 값이 빠지면 SUMWHY에 이유를 담고 1을 돌려준다.
read_summary() {
	local s=$1 g k v
	SUMWHY=""
	[ -f "$s" ] || { SUMWHY="summary file missing"; return 1; }
	tr -d '\r' <"$s" | grep -qx 'summary-complete' || SUMWHY="no summary-complete line"
	for g in gen hot ctl; do
		for k in $GKEYS; do printf -v "V_${g}_$k" '%s' ""; done
	done
	for g in gen $2; do
		for k in $GKEYS; do
			v=$(sv "${g}_$k" "$s")
			if isint "$v"; then printf -v "V_${g}_$k" '%s' "$v"; else SUMWHY="$SUMWHY ${g}_$k-missing"; fi
		done
	done
	[ -z "$SUMWHY" ]
}
val() { local n="V_$1_$2"; echo "${!n}"; }

# 집단 하나의 대조식. 맞지 않으면 집계를 믿을 수 없으므로 즉시 중단(측정 불성립)이다.
identities() {
	local label=$1 g=$2 is rs r201 r409 r400 ro ob ex osum
	is=$(val "$g" iter_started); rs=$(val "$g" req_started); ob=$(val "$g" over_skipped); ex=$(val "$g" iter_exception)
	r201=$(val "$g" r201); r409=$(val "$g" r409_seat_taken); r400=$(val "$g" r400_invalid_seats); ro=$(val "$g" other)
	osum=$(( $(val "$g" other_409) + $(val "$g" other_400) + $(val "$g" other_timeout) + $(val "$g" other_conn) + $(val "$g" other_5xx) + $(val "$g" other_status) ))
	[ "$ex" = 0 ] || fail "$label" "load tool failure: $g iterations ended with a script exception ($ex)"
	[ "$is" = $((rs + ob)) ] || fail "$label" "aggregation failure: $g iter_started($is) != req_started($rs) + over_skipped($ob)"
	[ "$rs" = $((r201 + r409 + r400 + ro)) ] || fail "$label" "aggregation failure: $g req_started($rs) != 201+409+400+other ($r201+$r409+$r400+$ro)"
	[ "$ro" = "$osum" ] || fail "$label" "aggregation failure: $g other($ro) != sum of its kinds ($osum)"
}

group_line() {
	local g=$1 name=$2 planned=$3 interrupted=$4
	echo "$name: planned=$planned starts=$(val "$g" req_started) 201=$(val "$g" r201) 409_SEAT_TAKEN=$(val "$g" r409_seat_taken) 400_INVALID_SEATS=$(val "$g" r400_invalid_seats) other=$(val "$g" other) (409 other=$(val "$g" other_409) 400 other=$(val "$g" other_400) timeout=$(val "$g" other_timeout) conn=$(val "$g" other_conn) 5xx=$(val "$g" other_5xx) other status=$(val "$g" other_status)) dropped=$(val "$g" dropped) interrupted=$interrupted over_skipped=$(val "$g" over_skipped)"
}

# k6 출력의 "N complete and M interrupted iterations" 가운데 마지막 것의 M. 없으면 빈 값.
k6_interrupted() { tr -d '\r' <"$1" | grep -oE '[0-9]+ interrupted iterations' | tail -1 | grep -oE '^[0-9]+'; }

# ---------------------------------------------------------------- 표본 수집기(1차 v1-quantity:perf/run-all.sh에서 옮김, DB만 seat_hot으로)
sleep_tick() {
	local f
	f=$(date +%N)
	sleep "$(awk -v n="$f" 'BEGIN { printf "%.3f", 1 - n / 1e9 }')"
}
sampler_pg() {
	while :; do
		# 연결마다 한 줄: 시각|pid|pg_blocking_pids|state|대기 이벤트 형식|대기 이벤트|xact_start|state_change|쿼리 앞부분 80자
		MSYS_NO_PATHCONV=1 docker exec "$DB" psql -X -U perf -d "$HOTDB" -AtF'|' -c "select extract(epoch from clock_timestamp()), pid, pg_blocking_pids(pid)::text, coalesce(state, '-'), coalesce(wait_event_type, '-'), coalesce(wait_event, '-'), coalesce(xact_start::text, '-'), coalesce(state_change::text, '-'), left(regexp_replace(coalesce(query, ''), '[|[:space:]]+', ' ', 'g'), 80) from pg_stat_activity where datname = '$HOTDB' and application_name = '$JDBC_APP'" 2>/dev/null | tr -d '\r' >>"$1"
		sleep_tick
	done
}
# 앱 로그의 HikariCP debug 줄. 출력: 줄마다 "epoch 종류 waiting". 로그 시각의 오프셋을 빼서 UTC epoch로 맞춘다.
hikari_lines() {
	gawk '
		{ k = "" }
		/ - Pool stats \(total=/ { k = "stats" }
		/ - Connection not added, stats \(total=/ { k = "notadded" }
		k != "" {
			if (!match($1, /^([0-9]+)-([0-9]+)-([0-9]+)T([0-9]+):([0-9]+):([0-9]+)(\.[0-9]+)?([+-])([0-9]+):([0-9]+)$/, t)) next
			e = mktime(t[1] " " t[2] " " t[3] " " t[4] " " t[5] " " t[6], 1) + (t[7] == "" ? 0 : t[7])
			off = (t[9] * 3600 + t[10] * 60) * (t[8] == "+" ? 1 : -1)
			if (!match($0, /waiting=([0-9]+)/, w)) next
			printf "%.3f %s %d\n", e - off, k, w[1]
		}' "$1"
}

# 준비 선점 실패: 남은 단계를 건너뛰고 정리·종료 확인·불변 조건 검사만 한 뒤 조건 미달로 끝낸다(다시 도는 것은 부르는 쪽).
# 인자: 표시 이름, 이름, 단계, 집단, 시도, 일반 예정, 인기 예정, 조건 미달 이유, 건너뛴 것
skip_main() {
	local label=$1 name=$2 stage=$3 group=$4 attempt=$5 gp=$6 hp=$7 pidp=$APP_PID
	UNMET_WHY="$UNMET_WHY $8;"
	sum "  $9"
	drain || fail "$label" "requests still in progress 120s after the prep (or pg_stat_activity unreadable)"
	stop_app
	end_check "$label" "$pidp"
	sql_check "$label"
	sum "  sql: invariants.sql exit 0, both markers, violations 0 | db: $TALLY | end: $ENDCHK"
	sum "    condition NOT MET:$UNMET_WHY raw files kept"
	OUTCOME=unmet
	printf '%s\n' "$label	$name	$stage	$group	$attempt	unmet	$gp	-	-	-	-	-	-	-	-	$hp	-	-	-	-	-	-	-	-	-	-	-	-	-	$(tv holds_train1)	-	-" >>"$TSV"
}

# ---------------------------------------------------------------- 실행 하나
# 인자: 이름, 단계(R), 집단(hot|ctl), 본 실행 초, 표본(yes|no), 시도(1|2)
# 즉시 중단은 fail로 멈춘다. 끝나면 OUTCOME=ok 또는 OUTCOME=unmet, UNMET_WHY에 이유를 담는다. runs.tsv에 한 줄을 남긴다.
run_one() {
	local name=$1 stage=$2 group=$3 secs=$4 smp=$5 attempt=$6
	local run="$TS-$name-a$attempt" label="$name-a$attempt"
	local n hp gp prep1 w0 w1 kint wint mint ws wv pid hot_name gen_int hot_int win winrc short_note=""
	gp=$((GEN_RATE * secs)); hp=$((stage * secs))
	hot_name=$([ "$group" = ctl ] && echo control || echo hot)
	UNMET_WHY=""
	sum ""
	sum "== $label: stage R=$stage ($([ "$stage" = 0 ] && echo "baseline, general group only" || echo "$hot_name group ${stage}/s")), general ${GEN_RATE}/s, main ${secs}s, sample=$smp"
	n=$(app_sessions) || fail "$label" "could not count $JDBC_APP sessions before the reset"
	[ "$n" = 0 ] || fail "$label" "$n session(s) named $JDBC_APP on $HOTDB before the reset"
	reset_data "$label"
	start_app "$label" "$smp"
	app_checks "$label"
	sum "  start: app pid $APP_PID java ${JAVA_VER:-?} log $(basename "$APPLOG") | $RESETCHK | $APPCHK"

	# 예열: 열차 2 준비 선점 뒤 일반 집단 초당 15회와 인기 집단 초당 100회(대조 실행도 예열은 실제 선점 요청), 30초. 결과로 쓰지 않는다.
	prep_holds "$run" 2
	sum "  warmup prep (train 2, A1-A4 and A5-A8): http $PREP_CODES"
	if [ "$PREP_CODES" != "201 201" ]; then
		skip_main "$label" "$name" "$stage" "$group" "$attempt" "$gp" "$hp" "warmup prep http=$PREP_CODES (expected 201 201)" "warmup and main run skipped: the warmup prep holds failed"
		return
	fi
	k6run "$run" w 2 hot "$WARM_HOT" "$WARM_S"
	local wrc=$K6_RC
	[ -f "$RUNDIR/$run-w-summary.txt" ] || fail "$label" "load tool failure: k6 warmup produced no summary (exit $wrc, $run-w-k6.log)"
	read_summary "$RUNDIR/$run-w-summary.txt" hot || fail "$label" "aggregation failure: warmup summary ($SUMWHY)"
	identities "$label-warmup" gen; identities "$label-warmup" hot
	wint=$(k6_interrupted "$RUNDIR/$run-w-k6.log")
	sum "  warmup (train 2, reference only): k6 exit=$wrc k6 interrupted=${wint:-not in output} | $(group_line gen general $((GEN_RATE * WARM_S)) $(( $(val gen iter_started) - $(val gen iter_finished) ))) | $(group_line hot hot $((WARM_HOT * WARM_S)) $(( $(val hot iter_started) - $(val hot iter_finished) )))"
	# 즉시 중단: 예열의 인기 집단에 201(준비 사용자의 선점은 k6 밖이라 세지 않는다)
	[ "$(val hot r201)" = 0 ] || fail "$label" "immediate stop: hot group got 201 in the warmup ($(val hot r201)); hot seats were not held"
	# 조건 미달: 예열의 k6 종료 코드, 중단된 반복(집단별 반복 시작 - 반복 종료, k6 출력의 interrupted)
	[ "$wrc" = 0 ] || UNMET_WHY="$UNMET_WHY warmup k6 exit=$wrc;"
	kint=$(( $(val gen iter_started) - $(val gen iter_finished) ))
	[ "$kint" = 0 ] || UNMET_WHY="$UNMET_WHY warmup general interrupted=$kint;"
	kint=$(( $(val hot iter_started) - $(val hot iter_finished) ))
	[ "$kint" = 0 ] || UNMET_WHY="$UNMET_WHY warmup hot interrupted=$kint;"
	if isint "${wint:-x}" && [ "$wint" != 0 ]; then UNMET_WHY="$UNMET_WHY warmup k6 interrupted=$wint;"; fi

	# 열차 1 준비 선점과 확인
	prep_holds "$run" 1
	prep1=$(prep_seats_train1) || fail "$label" "SQL failure: could not read the prep holds on train 1"
	sum "  prep (train 1, A1-A4 and A5-A8): http $PREP_CODES, seats of A1-A8 held by prep users (active) = $prep1"
	if [ "$PREP_CODES" != "201 201" ] || [ "$prep1" != 8 ]; then
		skip_main "$label" "$name" "$stage" "$group" "$attempt" "$gp" "$hp" "train 1 prep http=$PREP_CODES (expected 201 201), A1-A8 held by prep users = $prep1 (expected 8)" "main run skipped: the hot seats were not held before the main run"
		return
	fi

	# 본 실행
	if [ "$smp" = yes ]; then
		sampler_pg "$RUNDIR/$run-sample-pg.txt" &
		SAMPLER_PIDS="$SAMPLER_PIDS $!"
	fi
	w0=$EPOCHREALTIME
	k6run "$run" m 1 "$group" "$stage" "$secs"
	local mrc=$K6_RC
	w1=$EPOCHREALTIME
	stop_samplers
	pid=$APP_PID
	drain || fail "$label" "requests still in progress 120s after k6 ended (or pg_stat_activity unreadable)"
	stop_app
	end_check "$label" "$pid"
	sql_check "$label"

	# 집계. 요약이 없거나 대조식이 맞지 않으면 측정 불성립(즉시 중단)이다.
	ws=$RUNDIR/$run-m-summary.txt
	[ -f "$ws" ] || fail "$label" "load tool failure: k6 main run produced no summary (exit $mrc, $run-m-k6.log)"
	read_summary "$ws" "$group" || fail "$label" "aggregation failure: main summary ($SUMWHY)"
	identities "$label" gen
	[ "$stage" = 0 ] || identities "$label" "$group"
	# 일반 집단의 요청별 줄(load.js의 GEN 줄)을 뽑아 측정 창을 센다. 줄 수가 요청 시작 수와 다르면 원자료 수집 실패다.
	tr -d '\r' <"$RUNDIR/$run-m-k6.log" | grep -oE 'GEN [0-9]+ [0-9.]+ [^ "]+ [0-9.]+' >"$RUNDIR/$run-gen.txt"
	if [ "$BUNDLE" = short ]; then
		win=$(gawk -f perf/hot/window.awk "$RUNDIR/$run-gen.txt")
		winrc=$?
		short_note=" (short trial: the 5-55s window is not applied; reference only)"
	else
		win=$(gawk -v FROM="$WIN_FROM" -v TO="$WIN_TO" -f perf/hot/window.awk "$RUNDIR/$run-gen.txt")
		winrc=$?
	fi
	# window.awk는 종료 코드 0과 "lines=... starts_in_window=... n=... p50=... p95=... p99=... max=..." 한 줄이어야 한다.
	[ "$winrc" = 0 ] || fail "$label" "aggregation failure: window.awk exited $winrc"
	[[ "$win" =~ ^lines=[0-9]+\ starts_in_window=[0-9]+\ n=[0-9]+\ p50=[^\ ]+\ p95=[^\ ]+\ p99=[^\ ]+\ max=[^\ ]+$ ]] || fail "$label" "aggregation failure: window.awk output is not one result line: '$win'"
	wv() { echo "$win" | grep -oE "(^| )$1=[^ ]+" | sed 's/^ //' | cut -d= -f2; }
	[ "$(wv lines)" = "$(val gen req_started)" ] || fail "$label" "raw data failure: $(wv lines) GEN lines in $run-m-k6.log but general req_started=$(val gen req_started)"
	mint=$(k6_interrupted "$RUNDIR/$run-m-k6.log")
	gen_int=$(( $(val gen iter_started) - $(val gen iter_finished) ))
	hot_int=0
	[ "$stage" = 0 ] || hot_int=$(( $(val "$group" iter_started) - $(val "$group" iter_finished) ))

	sum "  main (train 1): k6 exit=$mrc k6 wall $(awk -v a="$w0" -v b="$w1" 'BEGIN { printf "%.1f", b - a }')s k6 interrupted=${mint:-not in output} vus_max=$(sv vus_max "$ws") (configured max general $GEN_MAX + hot/control $HOT_MAX)"
	sum "    $(group_line gen general "$gp" "$gen_int")"
	[ "$stage" = 0 ] || sum "    $(group_line "$group" "$hot_name" "$hp" "$hot_int")"
	if [ "$BUNDLE" = short ]; then sum "    general 201 latency, all requests (ms, nearest rank)$short_note: $win"
	else sum "    general window [${WIN_FROM}s, ${WIN_TO}s) 201 latency (ms, nearest rank): $win"; fi
	sum "    sql: invariants.sql exit 0, both markers, violations 0 | db: $TALLY"
	sum "    end: $ENDCHK"

	# 즉시 중단(5.5): 본 실행 인기 집단의 201, 대조 집단의 201·409
	if [ "$stage" != 0 ] && [ "$group" = hot ]; then
		[ "$(val hot r201)" = 0 ] || fail "$label" "immediate stop: hot group got 201 in the main run ($(val hot r201))"
	fi
	if [ "$stage" != 0 ] && [ "$group" = ctl ]; then
		local c409=$(( $(val ctl r409_seat_taken) + $(val ctl other_409) ))
		{ [ "$(val ctl r201)" = 0 ] && [ "$c409" = 0 ]; } || fail "$label" "immediate stop: control group got 201=$(val ctl r201) 409=$c409; the control path premise (rejected at format validation) does not hold - check the request and the response classification"
	fi

	# 조건 미달(3.6)
	[ "$mrc" = 0 ] || UNMET_WHY="$UNMET_WHY main k6 exit=$mrc;"
	if [ "$stage" != 0 ]; then
		[ "$(val "$group" req_started)" = "$hp" ] || UNMET_WHY="$UNMET_WHY $hot_name starts=$(val "$group" req_started) != planned $hp;"
	fi
	[ "$gen_int" = 0 ] || UNMET_WHY="$UNMET_WHY general interrupted=$gen_int;"
	[ "$hot_int" = 0 ] || UNMET_WHY="$UNMET_WHY $hot_name interrupted=$hot_int;"
	if isint "${mint:-x}" && [ "$mint" != 0 ]; then UNMET_WHY="$UNMET_WHY k6 interrupted=$mint;"; fi

	if [ "$smp" = yes ]; then
		# 표본 집계: gawk 종료 코드, 마지막 줄이 SAMPLE 한 줄, 본 실행 구간의 pg 표본과 HikariCP stats 줄이 있는지 본다. 어긋나면 집계 불가(즉시 중단).
		local src sline
		hikari_lines "$APPLOG" >"$RUNDIR/$run-hikari.txt"
		src=$?
		[ "$src" = 0 ] || fail "$label" "aggregation failure: hikari_lines (gawk) exited $src"
		gawk -v A="$w0" -v B="$w1" -f perf/hot/sample.awk "$RUNDIR/$run-sample-pg.txt" "$RUNDIR/$run-hikari.txt" >"$RUNDIR/$run-sample-per-second.txt"
		src=$?
		[ "$src" = 0 ] || fail "$label" "aggregation failure: sample.awk exited $src"
		sline=$(tail -1 "$RUNDIR/$run-sample-per-second.txt" | tr -d '\r')
		[ "$(grep -c '^SAMPLE ' "$RUNDIR/$run-sample-per-second.txt")" = 1 ] && [[ "$sline" == "SAMPLE "* ]] || fail "$label" "aggregation failure: $run-sample-per-second.txt does not end with one SAMPLE line"
		[[ "$sline" =~ \ pg_rows=[1-9] ]] || fail "$label" "aggregation failure: no pg_stat_activity samples in the main run window ($run-sample-pg.txt)"
		[[ "$sline" =~ \ hikari_stats_lines=[1-9] ]] || fail "$label" "aggregation failure: no HikariCP pool stats lines in the main run window ($run-hikari.txt from $(basename "$APPLOG"))"
		sum "    sample (diagnostic, not used for the judgment; 1s samples can miss short waits): $sline (per second: $run-sample-per-second.txt)"
	fi

	local nonh hh h201 h409 h400 hoth hd
	if [ "$stage" = 0 ]; then hh=0; h201=0; h409=0; h400=0; hoth=0; hd=0
	else hh=$(val "$group" req_started); h201=$(val "$group" r201); h409=$(( $(val "$group" r409_seat_taken) + $(val "$group" other_409) )); h400=$(( $(val "$group" r400_invalid_seats) + $(val "$group" other_400) )); hoth=$(val "$group" other); hd=$(val "$group" dropped); fi
	nonh=$(( $(val gen r409_seat_taken) + $(val gen r400_invalid_seats) + $(val gen other) ))
	if [ -z "$UNMET_WHY" ]; then OUTCOME=ok; else OUTCOME=unmet; sum "    condition NOT MET:$UNMET_WHY raw files kept"; fi
	printf '%s\n' "$label	$name	$stage	$group	$attempt	$OUTCOME	$gp	$(val gen req_started)	$(val gen r201)	$nonh	$(val gen r409_seat_taken)	$(val gen r400_invalid_seats)	$(val gen other)	$(val gen dropped)	$gen_int	$hp	$hh	$h201	$h409	$h400	$hoth	$hd	$hot_int	$(wv starts_in_window)	$(wv n)	$(wv p50)	$(wv p95)	$(wv p99)	$(wv max)	$(tv holds_train1)	$mrc	${mint:-none}" >>"$TSV"
	say "$label done ($OUTCOME)"
}

# ---------------------------------------------------------------- 시작 전 확인
say "hot/run start ($BUNDLE${L:+ L=$L}): results in $RUNDIR"
COMMIT=$(git rev-parse --short HEAD 2>/dev/null)
CHANGED=$(git status --porcelain 2>/dev/null)
if [ -z "$CHANGED" ]; then TREE="clean"; else TREE="CHANGED ($(echo "$CHANGED" | wc -l) entries: $(echo "$CHANGED" | awk '{ print $NF }' | paste -sd' '))"; fi
say "commit ${COMMIT:-unknown}, working tree $TREE"
sum "experiment 12 hot/run  bundle=$BUNDLE${L:+ L=$L}  args=$*  started=$(date '+%Y-%m-%d %H:%M:%S')  commit=${COMMIT:-unknown}  working tree=$TREE"
[ "$BUNDLE" = control ] && sum "control: repro folder $REPRO_DIR (verdict clear-impact, reproduced=$REPRO_REP, base p99=$REPRO_BASE ms)"
if [ -n "$CHANGED" ]; then
	[ "$BUNDLE" = short ] || fail preflight "the working tree is not clean ($TREE); measurement bundles run only on a clean tree"
	sum "WARNING: working tree not clean (allowed for the short trial only)"
fi
[ "$BUNDLE" = short ] && sum "short trial: checks aggregation and feasibility; numbers are not results, the judgment and the 5-55s window are not applied (experiment 12 4.4)"
sum "conditions: train 1 (1,000 seats) measured, train 2 warmup (${WARM_S}s, general ${GEN_RATE}/s + hot ${WARM_HOT}/s), hot seats A1-A8 held by two prep users before warmup (train 2) and main (train 1), general ${GEN_RATE}/s one seat each from the 992 seats A9-T50 in seat-id order, hot: one of A1-A8 uniformly, control: A99, planned = main seconds x rate (iterations at or above it end before the request), k6 VUs general pre=$GEN_PRE max=$GEN_MAX hot/control pre=$HOT_PRE max=$HOT_MAX, request timeout 60s, gracefulStop 90s, no think time, no retry"
sum "runs: $RUNS"
K6_EXE=$(command -v k6 2>/dev/null)
K6_VER_OUT=""
[ -n "$K6_EXE" ] && K6_VER_OUT=$("$K6_EXE" version 2>&1 | head -1)
sum "k6: windows direct, ${K6_EXE:-not found}, version: ${K6_VER_OUT:-n/a} (required $K6_VERSION)"
[ -n "$K6_EXE" ] || fail preflight "load tool failure: k6 not found on PATH"
echo "$K6_VER_OUT" | awk -v v="$K6_VERSION" 'NR == 1 && ($1 == "k6" || $1 == "k6.exe") && $2 == v { ok = 1 } END { exit !ok }' || fail preflight "k6 version is not $K6_VERSION ($K6_VER_OUT)"
command -v gawk >/dev/null 2>&1 || fail preflight "gawk not found"
docker info >/dev/null 2>&1 || fail preflight "Docker is not running"
state=$(docker inspect -f '{{.State.Running}}' "$DB" 2>/dev/null)
[ "$state" = true ] || fail preflight "$DB is not running (state '${state:-no such container}'); this script does not create or start it"
docker inspect -f '{{range .Mounts}}{{.Name}} {{end}}' "$DB" | grep -qw "$VOL" || fail preflight "$DB does not use volume $VOL"
for _ in $(seq 1 30); do MSYS_NO_PATHCONV=1 docker exec "$DB" pg_isready -U perf -d postgres >/dev/null 2>&1 && break; sleep 1; done
MSYS_NO_PATHCONV=1 docker exec "$DB" pg_isready -U perf -d postgres >/dev/null 2>&1 || fail preflight "$DB not ready within 30s"
exists=$(pq_admin "select count(*) from pg_database where datname = '$HOTDB'") || fail preflight "could not query pg_database"
[ "$exists" = 1 ] || fail preflight "database $HOTDB does not exist; do the first preparation in experiment 12 section 4.1 (this script does not create it)"
fly=$(pq "select string_agg(version || ':' || case when success then 't' else 'f' end, ' ' order by installed_rank) from flyway_schema_history") || fail preflight "could not read flyway_schema_history on $HOTDB; do the first preparation in experiment 12 section 4.1"
[ "$fly" = "$FLYWAY_EXPECTED" ] || fail preflight "flyway_schema_history on $HOTDB is '$fly', expected '$FLYWAY_EXPECTED'; do the first preparation in experiment 12 section 4.1"
SETTINGS=$(pq "select string_agg(name || '=' || setting || coalesce(unit, ''), ' ' order by name) from pg_settings where name in ('fsync', 'synchronous_commit', 'wal_sync_method', 'log_statement', 'max_connections', 'statement_timeout', 'lock_timeout', 'deadlock_timeout', 'idle_in_transaction_session_timeout', 'default_transaction_isolation', 'default_transaction_read_only')") || fail preflight "could not read pg_settings"
sum "db: $DB volume $VOL database $HOTDB $(pq "select version()" | cut -d' ' -f1-2)  flyway: $fly  $SETTINGS"
echo "$SETTINGS" | grep -q 'default_transaction_read_only=off' || fail preflight "default_transaction_read_only is not off"
POOL=$(grep -m1 -oE 'maximum-pool-size: *[0-9]+' src/main/resources/application.yaml | grep -oE '[0-9]+$')
sum "hikari maximum-pool-size: ${POOL:-not set} (src/main/resources/application.yaml; not overridden by this script)"
sum "app args: $(echo "$APP_ARGS" | sed 's/password=[^ ]*/password=(hidden)/')"
[ -z "$(listen_pid)" ] || fail preflight "port $PORT is already in use (pid $(listen_pid))"
printf '%s\n' "label	name	stage	group	attempt	outcome	gen_planned	gen_started	gen_201	gen_non201	gen_409	gen_400	gen_other	gen_dropped	gen_interrupted	hot_planned	hot_started	hot_201	hot_409	hot_400	hot_other	hot_dropped	hot_interrupted	win_starts	win_n	win_p50	win_p95	win_p99	win_max	holds_train1	k6_exit	k6_interrupted" >"$TSV"
say "preflight ok"

# ---------------------------------------------------------------- 실행 묶음
for entry in $RUNS; do
	IFS=: read -r name stage group secs smp <<<"$entry"
	run_one "$name" "$stage" "$group" "$secs" "$smp" 1
	if [ "$OUTCOME" = unmet ]; then
		[ "$BUNDLE" = short ] && fail "$name-a1" "short trial condition not met:$UNMET_WHY (no rerun for the short trial)"
		say "$name-a1 condition not met:$UNMET_WHY -> rerun once now"
		run_one "$name" "$stage" "$group" "$secs" "$smp" 2
		[ "$OUTCOME" = ok ] || fail "$name-a2" "condition not met twice:$UNMET_WHY (raw files of a1 and a2 kept)"
	fi
done

# ---------------------------------------------------------------- 판정
sum ""
jrc=0
case "$BUNDLE" in
	explore) gawk -F'\t' -v MODE=explore -f perf/hot/judge.awk "$TSV" >"$RUNDIR/judgment.txt"; jrc=$? ;;
	repro) gawk -F'\t' -v MODE=repro -v L="$L" -f perf/hot/judge.awk "$TSV" >"$RUNDIR/judgment.txt"; jrc=$? ;;
	control) gawk -F'\t' -v MODE=control -v L="$L" -v BASE_P99="$REPRO_BASE" -v REPRODUCED="$REPRO_REP" -f perf/hot/judge.awk "$TSV" >"$RUNDIR/judgment.txt"; jrc=$? ;;
esac
case "$BUNDLE" in
	explore|repro|control)
		# 판정: 종료 코드 0, JUDGE 줄이 하나이고 마지막 줄이며 이 묶음의 mode여야 한다. 어긋나면 집계 불가로 멈춘다(completed: yes를 쓰지 않는다).
		jlast=$(tail -1 "$RUNDIR/judgment.txt" 2>/dev/null | tr -d '\r')
		[ "$jrc" = 0 ] || fail judgment "aggregation failure: judge.awk exited $jrc (${jlast:-no output})"
		[ "$(grep -c '^JUDGE ' "$RUNDIR/judgment.txt")" = 1 ] && [[ "$jlast" == "JUDGE mode=$BUNDLE "* ]] || fail judgment "aggregation failure: judgment.txt does not end with one 'JUDGE mode=$BUNDLE' line (last line: '${jlast:-none}')"
		sum "== judgment ($BUNDLE)"
		sed 's/^/  /' "$RUNDIR/judgment.txt" >>"$SUM"
		;;
esac
[ "$BUNDLE" = explore ] && sum "next: report the explore results and the proposed L to the owner; run 'repro <L>' only after the owner confirms L"
[ "$BUNDLE" = repro ] && sum "next: control only if the verdict is clear-impact (bundle 'control $RUNDIR'), then 'sample $L'"
sum "seat_hot: kept (not dropped by this script)"
sum "completed: yes  finished=$(date '+%Y-%m-%d %H:%M:%S')"
FINAL="hot/run: finished - summary: $SUM"
say "all done"
}
main "$@"
