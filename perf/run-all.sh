#!/usr/bin/env bash
# 실험 11(13-8 관측, ADR 0013)을 사람 손 없이 한 번에 돌린다. 조건과 근거는 실험 11 문서 1~5절에 있다.
# 사용(Git Bash, 저장소 루트): bash perf/run-all.sh <observe|short>
#   observe: 관측(패턴마다 초당 50회 × 8초 = 예정 400회). 작업 트리가 깨끗하지 않으면 시작하지 않는다.
#   short: 짧은 시험(패턴마다 초당 5회 × 4초 = 예정 20회). 제어 흐름과 결과 생성만 확인한다. 결과로 쓰지 않는다.
#   값은 아래에 고정하고 환경 변수로 받지 않는다. 손으로 넣은 값이 터미널에 남아 관측에 섞이지 않게 하려는 것이다.
#   옛 형식(방식 인자 pessimistic-lock|conditional-update|redis, 둘째 인자 short|rig-check)은 13-2 뒤로 쓰지 않는다.
#   인자 확인은 이 스크립트에서 가장 먼저 한다. Docker, psql, reset.sql, 애플리케이션보다 앞이다.
# 측정 장치: k6는 Windows에서 직접 실행한다(v2.4.0, PATH에서 찾는다). DB는 기존 perf-pg 컨테이너 안의 seat_obs다.
#   perf-pg와 seat_obs를 만들지 않는다. 없으면 멈춘다. seat_obs의 첫 준비는 소유자가 실험 11 문서 4.1대로 한다.
#   perf DB(수량 버전, 보존 대상, ADR 0013 결정 10)에는 연결하지 않는다. 관리용 postgres DB는 seat_obs가 있는지 보는 데만 쓴다.
# 패턴(전체 all → 한 호차 car-A)마다: 세션 없음 확인 -> reset.sql(종료 코드, 끝 표시, 초기 좌석 수) -> 애플리케이션 시작 -> 시작 뒤 확인
#   -> 예열(열차 2) -> 본 실행(열차 1) -> 요청 정리 -> 애플리케이션 종료와 종료 확인 -> invariants.sql(종료 코드, 두 끝 표시의 순서) -> 판정
# 멈추는 것(그 자리에서, DB를 초기화하지 않고 원자료를 남긴다): 불변 조건 위반, SQL 실패, 판정 요청 항목(실험 11 문서 5.4)
# 멈추지 않는 것: 비교 성립 조건 미충족(조건 미달). 남은 패턴을 돌고 끝에 표시한다.
# 결과: perf/results/<시각>-obs[-short]/summary.txt 하나에 모은다. k6 출력, 요약, CSV, SQL 출력, 애플리케이션 로그도 같은 폴더에 두고 커밋하지 않는다.
# 측정용 DB의 설정은 바꾸지 않는다. 읽어서 요약 파일에 적기만 한다. 컨테이너와 볼륨을 만들거나 지우지 않는다(작업 규칙 9절).
# 본문 전체를 함수로 감싼다. bash는 스크립트를 읽어 가며 실행하므로, 도는 중에 파일이 바뀌면 그 실행이 깨진다. 함수는 호출 전에 끝까지 읽힌다.
main() {
set -u

# ---------------------------------------------------------------- 인자 확인(가장 먼저)
usage() {
	echo "usage: bash perf/run-all.sh <observe|short>" >&2
	echo "  old method arguments (pessimistic-lock, conditional-update, redis, short/rig-check as a second argument) are not used after stage 13-2" >&2
	exit 2
}
[ $# -eq 1 ] || usage
case "$1" in
	observe) KIND=observe; RATE=50; DUR_S=8 ;;
	short) KIND=short; RATE=5; DUR_S=4 ;;
	*) usage ;;
esac
# 예정 횟수. 좌석 선택 시작의 상한이고, 비교 성립 조건(좌석 선택 시작 = 예정)의 기준이다.
# k6가 시작한 반복이 이보다 많으면 hold-creation.js가 넘친 반복을 조회 전에 끝내고 over_skipped로 센다.
PLANNED=$((RATE * DUR_S))

K6_VERSION=v2.4.0
# k6 가상 사용자(미리 만들어 두는 수, 최대 수)
PRE=50
MAX=200
SEATS=2
PORT=18080
DB=perf-pg
VOL=perf-pg-data
OBSDB=seat_obs
# 예매 서버가 application.yaml의 ApplicationName으로 붙이는 이름. 요청 정리와 종료 확인이 이 이름으로 세션을 고른다.
JDBC_APP='train-reservation'
# 애플리케이션의 main 클래스 이름. 종료 확인에서 이 이름이 명령줄에 든 java.exe가 없는지 본다.
APP_MAIN='TrainReservationSpringApplication'
# Flyway가 적용해 있어야 하는 판(version:success, installed_rank 순)
FLYWAY_EXPECTED='1:t 2:t 3:t 4:t 5:t 6:t'
# 한 호차(A호차 50석)의 매진 값: 선점 25, 활성 연결 50(요청당 2석)
CAR_HOLDS=25
CAR_LINKS=50

cd "$(dirname "$0")/.." || exit 1
TS=$(date +%Y%m%d-%H%M%S)
RUNDIR=perf/results/$TS-obs
[ "$KIND" = short ] && RUNDIR=$RUNDIR-short
mkdir -p "$RUNDIR"
SUM=$RUNDIR/summary.txt
LOG=$RUNDIR/run.log
APPLOG=$RUNDIR/app.log
APP_PID=""
GRADLE_PID=""
UNMET=""
FINAL="run-all: stopped (unexpected exit) - summary: $SUM"

say() { echo "[$(date +%H:%M:%S)] $*"; echo "[$(date +%H:%M:%S)] $*" >>"$LOG"; }
sum() { echo "$*" >>"$SUM"; }
# seat_obs에 SQL 한 문장. SQL 오류, 연결 오류, docker 오류는 0이 아닌 값으로 돌아온다. 실패를 0으로 읽지 않도록 부르는 쪽이 종료 코드를 본다.
pq() { MSYS_NO_PATHCONV=1 docker exec "$DB" psql -X -U perf -d "$OBSDB" -At -v ON_ERROR_STOP=1 -c "$1" 2>>"$LOG" | tr -d '\r'; return "${PIPESTATUS[0]}"; }
# 관리용 postgres DB에 SQL 한 문장. seat_obs가 있는지 보는 데만 쓴다.
pq_admin() { MSYS_NO_PATHCONV=1 docker exec "$DB" psql -X -U perf -d postgres -At -v ON_ERROR_STOP=1 -c "$1" 2>>"$LOG" | tr -d '\r'; return "${PIPESTATUS[0]}"; }
isint() { [[ "$1" =~ ^[0-9]+$ ]]; }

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
	stop_app
	echo "$FINAL"
}

fail() {
	trap - INT TERM
	sum ""
	sum "STOPPED at: $1"
	sum "reason: $2"
	sum "seat_obs is left as it was at the stop (no reset after it); perf DB, perf-pg and volume $VOL were not touched by this script"
	sum "completed: no"
	say "STOPPED at $1: $2"
	FINAL="run-all: stopped at $1 - summary: $SUM"
	exit 1
}

trap cleanup EXIT
trap 'fail interrupted "signal received"' INT TERM

listen_pid() {
	netstat -ano 2>/dev/null | awk -v p=":$PORT" '$2 ~ p"$" && $4 == "LISTENING" { print $5; exit }'
}

# seat_obs에 붙은 이 애플리케이션의 세션 수. 읽지 못하면 실패를 돌려준다(0으로 읽지 않는다).
app_sessions() {
	local n
	n=$(pq "select count(*) from pg_stat_activity where datname = '$OBSDB' and application_name = '$JDBC_APP'") || return 1
	isint "$n" || return 1
	echo "$n"
}

# 처리 중인 요청 확인: 1초마다, 연속 3번 0이면 통과. 120초 안에 통과하지 못하면 실패다.
drain() {
	local z=0 n i
	for i in $(seq 1 120); do
		n=$(pq "select count(*) from pg_stat_activity where datname = '$OBSDB' and application_name = '$JDBC_APP' and state <> 'idle'") || return 1
		if [ "$n" = "0" ]; then z=$((z + 1)); else z=0; fi
		if [ $z -ge 3 ]; then echo "drained after ${i}s" >>"$LOG"; return 0; fi
		sleep 1
	done
	return 1
}

# 애플리케이션 종료 확인. 포트가 빈 것만 보지 않는다.
#   (1) 18080을 듣는 프로세스가 없다 (2) 내린 PID가 끝났다 (3) main 클래스 이름이 명령줄에 든 java.exe가 없다. 1초 간격으로 3번 본다.
#   (4) seat_obs에 train-reservation 세션이 30초 안에 0이 된다. 세션을 끊지 않고 기다리기만 한다. 남으면 멈춘다.
end_check() {
	local label=$1 pid=$2 i lp out n=""
	for i in 1 2 3; do
		[ "$i" -gt 1 ] && sleep 1
		lp=$(listen_pid)
		[ -z "$lp" ] || fail "$label" "port $PORT is still listening after the stop (pid $lp)"
		if [ -n "$pid" ] && tasklist //FI "PID eq $pid" //NH 2>/dev/null | grep -qw "$pid"; then
			fail "$label" "the application pid $pid is still running after the stop"
		fi
		out=$(powershell.exe -NoProfile -NonInteractive -Command "\$n = @(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" -ErrorAction Stop | Where-Object { \$_.CommandLine -like '*$APP_MAIN*' }).Count; 'count=' + \$n" 2>/dev/null | tr -d '\r')
		[[ "$out" =~ ^count=[0-9]+$ ]] || fail "$label" "could not read the java process list (output: ${out:-none}); not read as 0"
		[ "$out" = count=0 ] || fail "$label" "a java process with $APP_MAIN on its command line is still running (${out#count=})"
	done
	for _ in $(seq 1 30); do
		n=$(app_sessions) || fail "$label" "could not count $JDBC_APP sessions on $OBSDB"
		[ "$n" = 0 ] && break
		sleep 1
	done
	[ "$n" = 0 ] || fail "$label" "$n session(s) named $JDBC_APP still on $OBSDB 30s after the application stopped (not terminated by this script)"
	ENDCHK="port $PORT free, pid ${pid:-?} ended, no java process with $APP_MAIN (3 observations 1s apart), $JDBC_APP sessions on $OBSDB = 0"
}

# reset.sql: 종료 코드 0, 마지막 줄 reset-done, 그 뒤 초기 상태(열차 1·2 각 좌석 1,000, 선점 0, 연결 0, 열차 2개)를 확인한다.
reset_data() {
	local label=$1 out=$RUNDIR/$1-reset.txt rc last state
	MSYS_NO_PATHCONV=1 docker exec -i "$DB" psql -X -U perf -d "$OBSDB" -q -v ON_ERROR_STOP=1 -f - <perf/reset.sql >"$out" 2>&1
	rc=$?
	last=$(tr -d '\r' <"$out" | sed '/^$/d' | tail -1)
	[ "$rc" = 0 ] || fail "$label" "reset.sql exited $rc ($(basename "$out"): ${last:-no output}); SQL failure"
	[ "$last" = reset-done ] || fail "$label" "reset.sql exited 0 but its last line is '${last:-none}', not reset-done; SQL failure"
	state=$(pq "select (select count(*) from seat where train_id = 1) || ' ' || (select count(*) from seat where train_id = 2) || ' ' || (select count(*) from hold) || ' ' || (select count(*) from hold_seat) || ' ' || (select count(*) from train)") || fail "$label" "could not read the state after reset.sql"
	[ "$state" = "1000 1000 0 0 2" ] || fail "$label" "state after reset.sql is '$state' (seats train1, seats train2, holds, links, trains), expected '1000 1000 0 0 2'"
	RESETCHK="reset.sql exit 0, last line reset-done, seats train1=1000 train2=1000 holds=0 links=0 trains=2"
}

# invariants.sql: 종료 코드 0, invariants-done 한 번, tally-done 한 번, invariants-done이 tally-done보다 앞, tally-done이 마지막 줄.
# tee를 쓰지 않고 파일로 바로 보낸다. psql의 종료 코드가 파이프에 가려지지 않게 하려는 것이다.
# 하나라도 어긋나면 "SQL 실패"로 멈춘다. 출력이 비었어도 위반 0으로 세지 않는다.
sql_check() {
	local label=$1 range=$2 out=$RUNDIR/$1-invariants.txt rc li lt last txt
	MSYS_NO_PATHCONV=1 docker exec -i "$DB" psql -X -U perf -d "$OBSDB" -q -v ON_ERROR_STOP=1 -v range="$range" -f - <perf/invariants.sql >"$out" 2>&1
	rc=$?
	# 원본 출력 파일은 고치지 않는다. 판정은 줄 끝 CR을 지운 사본(변수)으로 한다.
	txt=$(tr -d '\r' <"$out")
	[ "$rc" = 0 ] || fail "$label" "SQL failure: invariants.sql exited $rc ($(basename "$out"): $(echo "$txt" | sed '/^$/d' | tail -1)); the invariant check was not done"
	[ "$(echo "$txt" | grep -c '^invariants-done$')" = 1 ] || fail "$label" "SQL failure: invariants.sql exited 0 but invariants-done does not appear exactly once"
	[ "$(echo "$txt" | grep -c '^tally-done$')" = 1 ] || fail "$label" "SQL failure: invariants.sql exited 0 but tally-done does not appear exactly once"
	li=$(echo "$txt" | grep -n '^invariants-done$' | cut -d: -f1)
	lt=$(echo "$txt" | grep -n '^tally-done$' | cut -d: -f1)
	[ "$li" -lt "$lt" ] || fail "$label" "SQL failure: tally-done comes before invariants-done"
	last=$(echo "$txt" | sed '/^$/d' | tail -1)
	[ "$last" = tally-done ] || fail "$label" "SQL failure: the last line is '$last', not tally-done"
	echo "$txt" | grep -qx "range $range" || fail "$label" "SQL failure: no 'range $range' line in $(basename "$out")"
	VIOL=$(echo "$txt" | head -n "$li" | grep -c '^violation ')
	VIOL_ROWS=$(echo "$txt" | head -n "$li" | grep '^violation ')
	TALLY=$(echo "$txt" | grep '^tally train=1 ')
	[ -n "$TALLY" ] || fail "$label" "SQL failure: no tally line in $(basename "$out")"
	SQLCHK="invariants.sql exit 0, invariants-done then tally-done (last line), range=$range"
}

# 집계 줄에서 값 하나
tv() { echo "$TALLY" | grep -oE "(^| )$1=[^ ]+" | cut -d= -f2; }

APP_ARGS="--server.port=$PORT --spring.datasource.url=jdbc:postgresql://localhost:15432/$OBSDB --spring.datasource.username=perf --spring.datasource.password=perf --reservation.expiration.enabled=false --reservation.recovery.enabled=false"
# 애플리케이션 시작. DB를 건드리지 않는다. JAVA_TOOL_OPTIONS는 걸지 않는다(터미널에 남은 값도 지운다).
start_app() {
	local label=$1 code=000
	APPLOG=$RUNDIR/app-$label.log
	for _ in $(seq 1 60); do [ -z "$(listen_pid)" ] && break; sleep 1; done
	[ -z "$(listen_pid)" ] || fail "$label" "port $PORT is still in use (pid $(listen_pid))"
	env -u JAVA_TOOL_OPTIONS ./gradlew :bootRun --args="$APP_ARGS" >"$APPLOG" 2>&1 &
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
	say "$label app up (pid $APP_PID, java ${JAVA_VER:-?})"
}

# 시작 뒤 확인: 열차 1·2의 잔여 1000, 열차 1의 좌석 조회에서 AVAILABLE 1,000개, train-reservation 세션 1개 이상
app_checks() {
	local label=$1 n t body got avail
	n=$(app_sessions) || fail "$label" "could not count $JDBC_APP sessions after the start"
	[ "$n" -ge 1 ] || fail "$label" "no DB session named $JDBC_APP on $OBSDB after the start; drain and the end check would not see the application"
	for t in 1 2; do
		body=$(curl -s --max-time 5 "http://127.0.0.1:$PORT/trains/$t")
		got=$(echo "$body" | grep -oE '"availableSeats":-?[0-9]+' | cut -d: -f2)
		[ "$got" = 1000 ] || fail "$label" "GET /trains/$t returned '${body:-nothing}', expected availableSeats=1000"
	done
	avail=$(curl -s --max-time 10 "http://127.0.0.1:$PORT/trains/1/seats" | grep -oE '"status":"AVAILABLE"' | wc -l)
	[ "$avail" = 1000 ] || fail "$label" "GET /trains/1/seats has $avail AVAILABLE seats, expected 1000"
	APPCHK="sessions named $JDBC_APP=$n, GET /trains/1 and /trains/2 availableSeats=1000, GET /trains/1/seats AVAILABLE=1000"
}

# k6 한 번(Windows에서 직접 실행). 요약은 <run>-summary.txt, k6 출력은 <run>-k6.log, main이면 요청별 기록 <run>.csv.
# k6가 0이 아닌 값으로 끝나면 멈춘다(원자료는 남는다).
k6run() {
	local run=$1 train=$2 range=$3 csv=$4
	local out=()
	[ "$csv" = yes ] && out=(--out "csv=$RUNDIR/$run.csv")
	echo "--- k6 $run train=$train range=$range rate=$RATE duration=${DUR_S}s" >>"$LOG"
	MSYS_NO_PATHCONV=1 K6_CSV_TIME_FORMAT=unix_micro BASE="http://127.0.0.1:$PORT" OUT="$RUNDIR" \
		TRAIN="$train" RANGE="$range" SEATS="$SEATS" RATE="$RATE" DURATION_S="$DUR_S" PRE="$PRE" MAX="$MAX" RUN="$run" \
		"$K6_EXE" run --no-color "${out[@]}" perf/hold-creation.js >"$RUNDIR/$run-k6.log" 2>&1
}

# 요약 파일에서 값 하나. 없으면 빈 값(0으로 채우지 않는다).
sv() { grep -oE "(^| )$1=[^ ]+" "$2" | head -1 | sed 's/^ //' | cut -d= -f2; }
# 응답시간 줄. n=0이면 "표본 없음".
dur() {
	local l
	l=$(grep "^$1(ms) " "$2" | sed "s/^$1(ms) //")
	if [ -z "$l" ]; then echo "요약에 없음"; elif [ "$l" = "n=0 none" ]; then echo "표본 없음(n=0)"; else echo "$l"; fi
}
obsv() { local v; v=$(sv "$1" "$2"); case "$v" in "") echo "요약에 없음" ;; none) echo "표본 없음" ;; *) echo "${v}s" ;; esac; }

# k6 출력의 "N complete and M interrupted iterations" 가운데 마지막 것의 M. 없으면 "k6 출력에 없음".
k6_interrupted() {
	local m
	m=$(tr -d '\r' <"$1" | grep -oE '[0-9]+ interrupted iterations' | tail -1 | grep -oE '^[0-9]+')
	echo "${m:-k6 출력에 없음}"
}

SUMMARY_KEYS="iter_started select_started over_skipped iter_finished iter_exception iterations dropped_iterations get_total get_200 get_error get_timeout get_conn get_5xx get_non200 get_body insufficient hold_total hold_201 hold_409_seat_taken hold_error hold_5xx hold_timeout hold_conn hold_unexpected hold_unexpected_409_user_limit hold_unexpected_409_other hold_unexpected_400 hold_unexpected_404 hold_unexpected_422 hold_unexpected_other"

# 요약 파일을 읽어 V_<키>에 담는다. 파일이 없거나 summary-complete가 없거나 키가 하나라도 빠지면 SUMOK=no(값을 0으로 채우지 않는다).
read_summary() {
	local s=$1 k v
	SUMOK=yes; SUMWHY=""
	if [ ! -f "$s" ]; then SUMOK=no; SUMWHY="summary file missing"; return; fi
	if ! tr -d '\r' <"$s" | grep -qx 'summary-complete'; then SUMOK=no; SUMWHY="no summary-complete line"; fi
	for k in $SUMMARY_KEYS; do
		v=$(sv "$k" "$s")
		if isint "$v"; then printf -v "V_$k" '%s' "$v"; else printf -v "V_$k" '%s' ""; SUMOK=no; SUMWHY="$SUMWHY ${k}missing"; fi
	done
}

# 예열 한 번(열차 2, 전체 범위). 결과로 쓰지 않지만 반복 수와 대조식을 적는다.
warmup_run() {
	local run=$1 s
	k6run "$run" 2 all no || fail "$run" "k6 exited with an error ($run-k6.log)"
	s=$RUNDIR/$run-summary.txt
	read_summary "$s"
	if [ "$SUMOK" = yes ]; then
		sum "  warmup $run (train 2, all, ${RATE}/s x ${DUR_S}s, planned $PLANNED; reference only): k6 started=$V_iter_started select_started=$V_select_started over_skipped=$V_over_skipped finished=$V_iter_finished dropped=$V_dropped_iterations get_200=$V_get_200 get_error=$V_get_error insufficient=$V_insufficient hold_total=$V_hold_total 201=$V_hold_201 409=$V_hold_409_seat_taken hold_error=$V_hold_error k6 interrupted=$(k6_interrupted "$RUNDIR/$run-k6.log")"
	else
		sum "  warmup $run: summary collection failed ($SUMWHY); values not filled with 0"
	fi
	say "$run done"
}

# 패턴 하나. 인자: 패턴 이름(all | car-A)
pattern() {
	local p=$1 n s inv t0 t1 why flags=""
	local main="$TS-$p-main" warm="$TS-$p-warmup"
	sum ""
	sum "== pattern $p (train 1 range $p; warmup on train 2)"
	n=$(app_sessions) || fail "$p" "could not count $JDBC_APP sessions before the reset"
	[ "$n" = 0 ] || fail "$p" "$n session(s) named $JDBC_APP on $OBSDB before the reset"
	reset_data "$p"
	start_app "$p"
	app_checks "$p"
	sum "  restart: app pid $APP_PID java ${JAVA_VER:-?} log $(basename "$APPLOG") | $RESETCHK | $APPCHK"
	warmup_run "$warm"
	t0=$EPOCHREALTIME
	k6run "$main" 1 "$p" yes || fail "$main" "k6 exited with an error ($main-k6.log)"
	t1=$EPOCHREALTIME
	drain || fail "$main" "requests still in progress 120s after k6 ended (or pg_stat_activity unreadable)"
	local pid=$APP_PID
	stop_app
	end_check "$main" "$pid"
	sql_check "$main" "$p"
	inv=$RUNDIR/$main-invariants.txt

	# 불변 조건 위반은 그 자리에서 멈춘다. 위반 행을 그대로 옮긴다.
	if [ "$VIOL" != 0 ]; then
		sum "  invariant violations: $VIOL (rows below, as returned by invariants.sql; file $(basename "$inv"))"
		echo "$VIOL_ROWS" | sed 's/^/    /' >>"$SUM"
		fail "$main" "invariant violation ($VIOL rows); seat_obs kept as it is"
	fi

	s=$RUNDIR/$main-summary.txt
	read_summary "$s"
	local kint wall holds active out
	kint=$(k6_interrupted "$RUNDIR/$main-k6.log")
	wall=$(awk -v a="$t0" -v b="$t1" 'BEGIN { printf "%.1f", b - a }')
	holds=$(tv holds); active=$(tv active_links); out=$(tv links_out_of_range)
	isint "$holds" && isint "$active" && isint "$out" || fail "$main" "SQL failure: tally line has no integer holds/active_links/links_out_of_range ($TALLY)"

	sum "  main $main (train 1, $p, ${RATE}/s x ${DUR_S}s, k6 wall ${wall}s)"
	if [ "$SUMOK" = yes ]; then
		local interrupted=$((V_iter_started - V_iter_finished))
		local rhs1=$((V_get_error + V_insufficient + V_hold_total))
		local rhs2=$((V_hold_201 + V_hold_409_seat_taken + V_hold_error))
		local errsum=$((V_hold_5xx + V_hold_timeout + V_hold_conn + V_hold_unexpected))
		local rhs0=$((V_select_started + V_over_skipped))
		local id0=holds id1=holds id2=holds id3=holds
		[ "$V_iter_started" = "$rhs0" ] || id0=FAILS
		[ "$V_select_started" = "$rhs1" ] || id1=FAILS
		[ "$V_hold_total" = "$rhs2" ] || id2=FAILS
		[ "$V_hold_error" = "$errsum" ] || id3=FAILS
		sum "    iterations: planned=$PLANNED k6 started=$V_iter_started select_started=$V_select_started over_skipped=$V_over_skipped finished=$V_iter_finished interrupted(started-finished)=$interrupted k6 interrupted=$kint exceptions=$V_iter_exception dropped_iterations=$V_dropped_iterations k6 iterations=$V_iterations"
		sum "    get: total=$V_get_total 200=$V_get_200 error=$V_get_error (timeout=$V_get_timeout conn=$V_get_conn 5xx=$V_get_5xx non200=$V_get_non200 body=$V_get_body)"
		sum "    insufficient=$V_insufficient"
		sum "    hold: total=$V_hold_total 201=$V_hold_201 409 SEAT_TAKEN=$V_hold_409_seat_taken error=$V_hold_error (5xx=$V_hold_5xx timeout=$V_hold_timeout conn=$V_hold_conn unexpected=$V_hold_unexpected [409 USER_LIMIT_EXCEEDED=$V_hold_unexpected_409_user_limit 409 other=$V_hold_unexpected_409_other 400=$V_hold_unexpected_400 404=$V_hold_unexpected_404 422=$V_hold_unexpected_422 other=$V_hold_unexpected_other])"
		sum "    identity 0: k6 started($V_iter_started) = select_started($V_select_started) + over_skipped($V_over_skipped) = $rhs0 -> $id0"
		sum "    identity 1: select_started($V_select_started) = get_error($V_get_error) + insufficient($V_insufficient) + hold_total($V_hold_total) = $rhs1 -> $id1"
		sum "    identity 2: hold_total($V_hold_total) = 201($V_hold_201) + SEAT_TAKEN($V_hold_409_seat_taken) + hold_error($V_hold_error) = $rhs2 -> $id2 (hold_error = 5xx+timeout+conn+unexpected = $errsum -> $id3)"
		sum "    latency get 200: $(dur dur_get_200 "$s")"
		sum "    latency hold 201: $(dur dur_hold_201 "$s")"
		sum "    latency hold 409 SEAT_TAKEN: $(dur dur_hold_409 "$s")"
		sum "    client-observed (from scenario start): first insufficient=$(obsv obs_first_insufficient_s "$s") last 201=$(obsv obs_last_201_s "$s")"
	else
		sum "    summary collection failed ($SUMWHY): k6 counts are not reported and not filled with 0; raw files: $main-summary.txt, $main-summary.json, $main-k6.log, $main.csv"
	fi
	sum "    sql: $SQLCHK"
	sum "    end: $ENDCHK"
	sum "    db: $TALLY"
	sum "    invariant violations: 0"

	# 판정 요청 항목(실험 11 문서 5.4): 원자료와 seat_obs를 그대로 두고 멈춘다.
	if [ "$SUMOK" = yes ]; then
		[ "$V_get_200" = 0 ] && flags="$flags; no successful seat query (get_200=0): seat selection was not observed"
		[ "$V_get_200" != 0 ] && [ "$V_hold_total" = 0 ] && [ "$V_insufficient" = 0 ] && flags="$flags; no hold request and no insufficient (seat selection was not observed)"
		[ "$V_hold_unexpected" != 0 ] && flags="$flags; hold_unexpected=$V_hold_unexpected (> 0)"
		[ "$V_hold_201" -gt "$holds" ] && flags="$flags; hold_201=$V_hold_201 is larger than committed holds=$holds"
		if [ "$p" = all ] && [ "$V_insufficient" != 0 ]; then flags="$flags; insufficient=$V_insufficient in the all pattern (expected 0)"; fi
		if [ "$p" = car-A ] && [ "$V_insufficient" != 0 ]; then
			{ [ "$holds" = "$CAR_HOLDS" ] && [ "$active" = "$CAR_LINKS" ] && [ "$out" = 0 ]; } || flags="$flags; insufficient observed but DB is holds=$holds active_links=$active links_out_of_range=$out (expected $CAR_HOLDS/$CAR_LINKS/0)"
		fi
	fi
	if [ "$p" = car-A ]; then
		[ "$holds" -gt "$CAR_HOLDS" ] && flags="$flags; committed holds=$holds > $CAR_HOLDS in car-A"
		[ "$out" != 0 ] && flags="$flags; links_out_of_range=$out in car-A (expected 0)"
	fi
	local diff="n/a (summary collection failed)"
	[ "$SUMOK" = yes ] && diff="committed holds - hold_201 = $((holds - V_hold_201)) (cause not determined unless request keys are matched)"
	local sold="n/a"
	[ "$p" = car-A ] && sold="car-A sold out in DB: $({ [ "$holds" = "$CAR_HOLDS" ] && [ "$active" = "$CAR_LINKS" ] && [ "$out" = 0 ]; } && echo yes || echo no) (holds=$holds active_links=$active links_out_of_range=$out, cap $CAR_HOLDS)"
	sum "    compare: $diff | $sold"

	# 비교 성립 조건(실험 11 문서 3.4). 미충족이면 끝에 조건 미달로 표시하고 남은 패턴은 돈다.
	why=""
	if [ "$SUMOK" = yes ]; then
		[ "$V_select_started" = "$PLANNED" ] || why="$why select_started=$V_select_started!=planned $PLANNED;"
		[ "$V_dropped_iterations" = 0 ] || why="$why dropped_iterations=$V_dropped_iterations;"
		[ "$((V_iter_started - V_iter_finished))" = 0 ] || why="$why interrupted=$((V_iter_started - V_iter_finished));"
		# k6 출력의 중단 수는 함께 적는 값이다. 줄이 없으면 기록만 하고(조건은 위의 started - finished로 본다), 숫자가 0이 아니면 미충족이다.
		if isint "$kint" && [ "$kint" != 0 ]; then why="$why k6 interrupted=$kint;"; fi
		[ "$id0" = holds ] || why="$why identity 0 fails;"
		[ "$id1" = holds ] || why="$why identity 1 fails;"
		{ [ "$id2" = holds ] && [ "$id3" = holds ]; } || why="$why identity 2 fails;"
	else
		why=" summary collection failed;"
	fi
	if [ -z "$why" ]; then
		sum "    comparison conditions: met (select_started=planned, identity 0 holds, dropped 0, interrupted 0, identities hold, SQL exit 0 with both markers)"
	else
		sum "    comparison conditions: NOT MET ->$why raw files kept; not used for the comparison of the two patterns"
		UNMET="$UNMET $p"
	fi

	if [ -n "$flags" ]; then
		sum "    needs judgment:${flags#;}"
		fail "$main" "needs judgment (${flags#; }); raw files and seat_obs kept"
	fi
	say "$p done (violations 0; comparison conditions: $([ -z "$why" ] && echo met || echo "NOT MET"))"
}

# ---------------------------------------------------------------- 시작 전 확인
say "run-all start ($KIND): results in $RUNDIR"
COMMIT=$(git rev-parse --short HEAD 2>/dev/null)
CHANGED=$(git status --porcelain 2>/dev/null)
if [ -z "$CHANGED" ]; then TREE="clean"; else TREE="CHANGED ($(echo "$CHANGED" | wc -l) entries: $(echo "$CHANGED" | awk '{ print $NF }' | paste -sd' '))"; fi
say "commit ${COMMIT:-unknown}, working tree $TREE"
sum "experiment 11 run-all  kind=$KIND  args=$*  started=$(date '+%Y-%m-%d %H:%M:%S')  commit=${COMMIT:-unknown}  working tree=$TREE"
if [ -n "$CHANGED" ]; then
	[ "$KIND" = observe ] && fail preflight "the working tree is not clean ($TREE); observe runs only on a clean tree"
	say "WARNING: the working tree is not clean; allowed only because kind=$KIND"
	sum "WARNING: working tree not clean (allowed for kind=short only)"
fi
case "$KIND" in
	observe) sum "kind observe: the observation (values fixed in the script and in experiment 11 sections 1-5)" ;;
	short) sum "kind short: short trial to check control flow and outputs; numbers are not results" ;;
esac
sum "conditions: patterns all -> car-A, train 1 (1,000 seats) observed, train 2 warmup (all, same rate), $SEATS seats per request, ${RATE}/s x ${DUR_S}s (constant-arrival-rate, planned $PLANNED = cap on seat selections; k6 iterations with iterationInTest >= $PLANNED end before the seat query as over_skipped), k6 VUs pre=$PRE max=$MAX, request timeout 60s, gracefulStop 90s, one user and request key per iteration (<run>-u/k-<iterationInTest>), no think time, no retry, no payment or cancel"
# k6를 가장 먼저 확인한다. 없거나 버전이 다르면 Docker와 DB를 건드리기 전에 멈춘다.
K6_EXE=$(command -v k6 2>/dev/null)
K6_VER_OUT=""
[ -n "$K6_EXE" ] && K6_VER_OUT=$("$K6_EXE" version 2>&1 | head -1)
sum "k6: windows direct, ${K6_EXE:-not found}, version: ${K6_VER_OUT:-n/a} (required $K6_VERSION), target http://127.0.0.1:$PORT"
[ -n "$K6_EXE" ] || fail preflight "k6 not found on PATH (install k6 $K6_VERSION for Windows)"
# Windows의 k6는 자기 이름을 k6.exe로 적는다(예: "k6.exe v2.4.0 (commit/…, go…, windows/amd64)").
echo "$K6_VER_OUT" | awk -v v="$K6_VERSION" 'NR == 1 && ($1 == "k6" || $1 == "k6.exe") && $2 == v { ok = 1 } END { exit !ok }' || fail preflight "k6 version is not $K6_VERSION ($K6_VER_OUT)"
docker info >/dev/null 2>&1 || fail preflight "Docker is not running"
# perf-pg는 만들지도 시작하지도 않는다(결정 10). 없거나 멈춰 있으면 멈춘다.
state=$(docker inspect -f '{{.State.Running}}' "$DB" 2>/dev/null)
[ "$state" = true ] || fail preflight "$DB is not running (state '${state:-no such container}'); this script does not create or start it"
docker inspect -f '{{range .Mounts}}{{.Name}} {{end}}' "$DB" | grep -qw "$VOL" || fail preflight "$DB does not use volume $VOL"
for _ in $(seq 1 30); do MSYS_NO_PATHCONV=1 docker exec "$DB" pg_isready -U perf -d postgres >/dev/null 2>&1 && break; sleep 1; done
MSYS_NO_PATHCONV=1 docker exec "$DB" pg_isready -U perf -d postgres >/dev/null 2>&1 || fail preflight "$DB not ready within 30s"
# seat_obs는 만들지 않는다. 없거나 V1~V6이 적용되지 않았으면 실험 11 문서 4.1의 첫 준비를 안내하고 멈춘다.
exists=$(pq_admin "select count(*) from pg_database where datname = '$OBSDB'") || fail preflight "could not query pg_database on the postgres admin database"
[ "$exists" = 1 ] || fail preflight "database $OBSDB does not exist; do the first preparation in experiment 11 section 4.1 (this script does not create it)"
fly=$(pq "select string_agg(version || ':' || case when success then 't' else 'f' end, ' ' order by installed_rank) from flyway_schema_history") || fail preflight "could not read flyway_schema_history on $OBSDB; do the first preparation in experiment 11 section 4.1"
[ "$fly" = "$FLYWAY_EXPECTED" ] || fail preflight "flyway_schema_history on $OBSDB is '$fly', expected '$FLYWAY_EXPECTED'; do the first preparation in experiment 11 section 4.1"
SETTINGS=$(pq "select string_agg(name || '=' || setting || coalesce(unit, ''), ' ' order by name) from pg_settings where name in ('fsync', 'synchronous_commit', 'wal_sync_method', 'log_statement', 'max_connections', 'statement_timeout', 'lock_timeout', 'deadlock_timeout', 'idle_in_transaction_session_timeout', 'default_transaction_isolation', 'default_transaction_read_only')") || fail preflight "could not read pg_settings"
sum "db: $DB volume $VOL database $OBSDB $(pq "select version()" | cut -d' ' -f1-2)  flyway: $fly  $SETTINGS"
echo "$SETTINGS" | grep -q 'fsync=on' || fail preflight "fsync is not on"
echo "$SETTINGS" | grep -q 'synchronous_commit=on' || fail preflight "synchronous_commit is not on"
echo "$SETTINGS" | grep -q 'log_statement=none' || fail preflight "log_statement is not none"
echo "$SETTINGS" | grep -q 'default_transaction_read_only=off' || fail preflight "default_transaction_read_only is not off"
POOL=$(grep -m1 -oE 'maximum-pool-size: *[0-9]+' src/main/resources/application.yaml | grep -oE '[0-9]+$')
sum "hikari maximum-pool-size: ${POOL:-not set (HikariCP default 10)} (src/main/resources/application.yaml; not overridden by this script)"
sum "app args: $(echo "$APP_ARGS" | sed 's/password=[^ ]*/password=(hidden)/')"
[ -z "$(listen_pid)" ] || fail preflight "port $PORT is already in use (pid $(listen_pid))"
say "preflight ok"

# ---------------------------------------------------------------- 패턴 둘
pattern all
pattern car-A

# ---------------------------------------------------------------- 끝
sum ""
sum "seat_obs: kept (not dropped by this script; dropping it is the owner's decision)"
if [ -z "$UNMET" ]; then
	sum "comparison conditions: met in both patterns"
	sum "completed: yes  finished=$(date '+%Y-%m-%d %H:%M:%S')"
	FINAL="run-all: finished - summary: $SUM"
else
	sum "comparison conditions: NOT MET in:$UNMET (raw files kept; ask for a judgment before running again)"
	sum "completed: no (conditions not met)  finished=$(date '+%Y-%m-%d %H:%M:%S')"
	FINAL="run-all: finished with conditions not met in:$UNMET - summary: $SUM"
fi
say "all done"
}
main "$@"
