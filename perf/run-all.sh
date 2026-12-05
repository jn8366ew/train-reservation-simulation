#!/usr/bin/env bash
# 실험 6(ADR 0009) 9단계의 측정 전체를 사람 손 없이 한 번에 돌린다. 틀은 실험 5(ADR 0008)의 것이다.
# 사용(Git Bash, 저장소 루트): bash perf/run-all.sh <pessimistic-lock|conditional-update> [short|rig-check]
#   첫 인자는 선점 생성 방식이다. 애플리케이션에 --reservation.hold-creation=<방식>으로 넘긴다.
#   둘째 인자가 없으면 본 측정이다.
#   short: 짧은 시험. 제어 흐름과 결과 생성을 확인한다. 값(5초, 천장 상한 초당 2,000건, 가상 사용자 200)은 아래에서 정한다.
#     환경 변수로 받지 않는다. 손으로 넣은 값이 터미널에 남아 본 측정에 섞이지 않게 하려는 것이다.
#     성능 합격을 보장하는 시험이 아니다. 실행 사이의 기다림(TIME_WAIT 확인)은 본 측정과 같은 코드로 돈다.
#     Windows의 k6로 돈 짧은 시험에서는 실행 사이에 18080의 TIME_WAIT가 1~2개였고 기다림이 0초였다(2026-12-04).
#   rig-check: 장치 합격 시험. 본 조건(60초, 가상 사용자 2,000)으로 GET 초당 1,000건을 한 번 돌리고 시계 감시를 켠다.
#     합격: 버려진 반복 0, 200이 아닌 응답 0, 가운데 구간 200이 초당 950건 이상, 시계 판정 통과.
# 측정 장치(ADR 0009): k6는 Windows에서 직접 실행한다(v2.4.0, PATH에서 찾는다). PostgreSQL은 Docker(perf-pg)에 둔다.
#   멈추는 시계 조건은 Windows 쪽이다(달력 시각과 단조 경과 시간). Docker 쪽 시계는 DB 환경의 진단값으로 기록만 한다.
# 결과: perf/results/<시각>-<방식>[-<둘째 인자>]/summary.txt 하나에 모은다. 요청별 기록과 표본 파일도 같은 폴더에 두고 커밋하지 않는다.
#
# 본 측정의 순서: 시작 전 확인(시계 검사 포함) -> 애플리케이션 시작 -> 예열 -> 천장 -> 몰리지 않을 때 -> 목표 장면 3번
#   -> 처음부터 매진 -> 애플리케이션을 HikariCP 진단 설정으로 다시 시작 -> 예열 -> 표본용 실행
# 8-2의 측정 2(성공 경로의 한계)는 하지 않는다(ADR 0009).
# 표준 출력에는 진행 상황만 한 줄씩 찍고, 자세한 출력은 결과 폴더의 run.log와 app.log로 보낸다.
# 측정용 DB의 설정은 바꾸지 않는다. 설정은 읽어서 요약 파일에 적기만 한다.
# 측정용 DB 컨테이너와 볼륨은 지우지 않는다(작업 규칙 9절). 시계 컨테이너(perf-clock)는 이 스크립트가 만들고 이름으로 지운다.
# 본문 전체를 함수로 감싼다. bash는 스크립트를 읽어 가며 실행하므로, 도는 중에 파일이 바뀌면 그 실행이 깨진다. 함수는 호출 전에 끝까지 읽힌다.
main() {
set -u

METHOD=${1:-}
KIND=${2:-full}
usage() { echo "usage: bash perf/run-all.sh <pessimistic-lock|conditional-update> [short|rig-check]" >&2; exit 2; }
case "$METHOD" in
	pessimistic-lock | conditional-update) ;;
	*) usage ;;
esac
case "$KIND" in
	full)
		DUR=60s; STEP=30s; WARM=30s; CEIL_MAX=128000
		# 가상 사용자 수(미리 만들어 두는 수와 최대 수). 2,000은 8-2의 합격 시험으로 정했다(실험 5 문서 3절).
		VUS=2000 ;;
	short) DUR=5s; STEP=5s; WARM=5s; CEIL_MAX=2000; VUS=200 ;;
	rig-check) DUR=60s; STEP=30s; WARM=30s; CEIL_MAX=1000; VUS=2000 ;;
	*) usage ;;
esac

# 실행 사이에 기다리는 기준: 18080의 TIME_WAIT(서버 쪽과 연결하는 쪽의 합)가 이 수보다 적어질 때까지, 최대 TW_MAX초.
TW_BELOW=100
TW_MAX=240
K6_VERSION=v2.4.0
PORT=18080
DB=perf-pg
VOL=perf-pg-data
# 예매 서버가 application.yaml의 ApplicationName으로 붙이는 이름(ADR 0010 재구성 B 단계). drain과 연결별 표본이 이 이름으로 세션을 고른다.
JDBC_APP='train-reservation'
# 표본용 실행에서만 켜는 HikariCP 정리 작업의 주기. JVM 시스템 속성이라 그 gradlew 명령에만 JAVA_TOOL_OPTIONS로 건다(ADR 0009).
HIKARI_PERIOD_MS=1000

# 시계 검사(ADR 0009). 멈추는 조건은 Windows 쪽 (달력 시각 - 단조 경과 시간)의 변화다.
# 문턱값은 임시 값이다. 장치 합격 시험에서 정상 시계의 변동을 재서 보고하고, 임의로 바꾸지 않는다.
WIN_PRE_TH=0.1     # 시작 전: 20초 동안의 누적 변화(첫 줄과 마지막 줄)의 문턱값(초)
WIN_RUN_TH=0.05    # 실행마다: k6 구간 안의 변화 폭의 문턱값(초)
# Docker 쪽 시계(진단값, 멈추지 않는다): perf-clock 컨테이너의 조회와 1초 기록
CLOCK=perf-clock
CLOCK_IMAGE=postgres:18
CLK_PRE_N=5        # 시작 전: 조회 수(Windows 시작 전 20초와 같은 구간)
CLK_PRE_GAP=5      # 시작 전: 조회 간격(초)

cd "$(dirname "$0")/.." || exit 1
TS=$(date +%Y%m%d-%H%M%S)
RUNDIR=perf/results/$TS-$METHOD
[ "$KIND" != full ] && RUNDIR=$RUNDIR-$KIND
mkdir -p "$RUNDIR"
SUM=$RUNDIR/summary.txt
LOG=$RUNDIR/run.log
APPLOG=$RUNDIR/app.log
CLOCK_Q=$RUNDIR/clock-queries.txt
CLOCK_MON=$RUNDIR/clock-monitor.txt
CLOCK_WIN=$RUNDIR/clock-win.txt
CLOCK_WIN_PIDF=$RUNDIR/clock-win.pid
WIN_CLOCK_PID=""
WIN_CLOCK_SH=""
APP_PID=""
GRADLE_PID=""
SAMPLER_PIDS=""
CLOCK_STARTED=no
CLOCK_MON_PID=""
CQ_PID=""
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

# ---------------------------------------------------------------- 시계
# Windows 쪽 시계(멈추는 조건, ADR 0009): PowerShell 프로세스 하나가 1초마다 "달력 시각(epoch 초) 단조 경과 시간(Stopwatch 초)"을
# clock-win.txt에 덧붙인다. (달력 - 경과)가 변하면 달력 시각이 단조 시계와 다르게 움직인 것이다.
#   스크립트 본문은 -Command로 넘기고 출력 경로는 환경 변수로 넘긴다. 프로세스는 처음에 자기 Windows PID를 파일에 쓰고, cleanup이 그 PID로 내린다.
#   소수점이 문화권 설정에 흔들리지 않게 InvariantCulture로 쓴다.
WIN_CLOCK_PS='$ic = [Globalization.CultureInfo]::InvariantCulture; [IO.File]::WriteAllText($env:PERF_CLOCK_WIN_PID, [string]$PID); $e = New-Object DateTime 1970, 1, 1, 0, 0, 0, ([DateTimeKind]::Utc); $sw = [Diagnostics.Stopwatch]::StartNew(); while ($true) { $c = ([DateTime]::UtcNow - $e).TotalSeconds; $m = $sw.Elapsed.TotalSeconds; [IO.File]::AppendAllText($env:PERF_CLOCK_WIN_OUT, $c.ToString("F6", $ic) + " " + $m.ToString("F6", $ic) + "`n"); Start-Sleep -Milliseconds 1000 }'

win_clock_start() {
	PERF_CLOCK_WIN_OUT=$(cygpath -w "$CLOCK_WIN") PERF_CLOCK_WIN_PID=$(cygpath -w "$CLOCK_WIN_PIDF") \
		powershell.exe -NoProfile -NonInteractive -Command "$WIN_CLOCK_PS" >>"$LOG" 2>&1 &
	WIN_CLOCK_SH=$!
	for _ in $(seq 1 20); do [ -s "$CLOCK_WIN_PIDF" ] && [ -s "$CLOCK_WIN" ] && break; sleep 0.5; done
	WIN_CLOCK_PID=$(tr -dc '0-9' <"$CLOCK_WIN_PIDF" 2>/dev/null)
	[ -n "$WIN_CLOCK_PID" ] && [ -s "$CLOCK_WIN" ]
}

# Windows 기록에서 달력 시각이 [a, b] 안인 줄. 출력: "줄수 누적변화(마지막-처음) 폭(최대-최소)". 줄이 둘보다 적으면 변화와 폭은 n/a.
win_window() {
	gawk -v a="$1" -v b="$2" '
		NF == 2 && $1 >= a && $1 <= b { d = $1 - $2; if (n == 0) { f = d; lo = d; hi = d } if (d < lo) lo = d; if (d > hi) hi = d; l = d; n++ }
		END { if (n < 2) printf "%d n/a n/a\n", n; else printf "%d %.4f %.4f\n", n, l - f, hi - lo }' "$CLOCK_WIN"
}

win_clock_stop() {
	if [ -n "$WIN_CLOCK_PID" ]; then
		taskkill //PID "$WIN_CLOCK_PID" //F >>"$LOG" 2>&1
		if tasklist //FI "PID eq $WIN_CLOCK_PID" //NH 2>/dev/null | grep -qw "$WIN_CLOCK_PID"; then
			sum "windows clock process (pid $WIN_CLOCK_PID): still running (end it by pid)"
		else
			sum "windows clock process (pid $WIN_CLOCK_PID): ended"
		fi
		WIN_CLOCK_PID=""
	fi
	[ -n "$WIN_CLOCK_SH" ] && kill "$WIN_CLOCK_SH" 2>/dev/null
	WIN_CLOCK_SH=""
}

# Docker 쪽 시계(DB 환경의 진단값, 멈추는 조건이 아니다): perf-clock 컨테이너 하나가 두 가지를 한다.
#   1초 간격 기록: 컨테이너의 주 프로세스가 1초마다 "달력 시각 uptime"을 내보낸다. Windows 쪽이 받은 시각을 붙여 clock-monitor.txt에 남긴다.
#   조회 채널: 시작 전 확인에서 그 컨테이너에 docker exec를 한 번 열어 두고, 줄 하나를 보내면 "달력 시각 uptime"을 돌려받는다.
#     조회마다 docker exec를 부르면 한 번에 약 0.25초가 걸린다(9-2a에서 쟀다). 열어 둔 채널은 약 0.015초였다.
#     측정 중인 실행 동안에는 docker exec를 새로 부르지 않는다(표본용 실행의 pg_stat_activity 표본은 예외다. 그 실행은 진단용이다).
# 익명 볼륨이 생기지 않게 이미지의 VOLUME 자리(/var/lib/postgresql)에 tmpfs를 붙인다. 정리는 이름으로만 하고 -v는 쓰지 않는다.
CLOCK_LOOP='while :; do read u _ </proc/uptime; echo "$(date +%s.%N) $u"; sleep 1; done'
CLOCK_SERVE='while read x; do read u _ </proc/uptime; echo "$(date +%s.%N) $u"; done'

# 조회 한 번: Windows 시각 H0 -> Docker 쪽 달력 시각 G와 uptime U -> Windows 시각 H1. 성공하면 Q="H0 G U H1".
# 시각 차이(G - Windows)의 범위는 [G - H1, G - H0]이다. 줄마다 걸린 시간(H1 - H0)을 함께 남긴다.
# 답이 5초 안에 오지 않으면 채널을 버린다. 늦은 답이 다음 조회에 섞이지 않게 하려는 것이다.
clock_query() {
	local h0 g u h1
	Q=""
	if [ -z "${CQ[1]:-}" ] || [ "${CQ_BROKEN:-no}" = yes ]; then echo "$1 failed (channel not available)" >>"$CLOCK_Q"; return 1; fi
	h0=$EPOCHREALTIME
	printf 'q\n' >&"${CQ[1]}" 2>/dev/null || { CQ_BROKEN=yes; echo "$1 failed (write)" >>"$CLOCK_Q"; return 1; }
	read -r -t 5 g u <&"${CQ[0]}" || { CQ_BROKEN=yes; echo "$1 failed (no reply within 5s)" >>"$CLOCK_Q"; return 1; }
	h1=$EPOCHREALTIME
	Q="$h0 $g $u $h1"
	awk -v l="$1" -v q="$Q" 'BEGIN { split(q, x, " "); printf "%s %s latency=%.4f offset=[%.4f,%.4f]\n", l, q, x[4] - x[1], x[2] - x[4], x[2] - x[1] }' >>"$CLOCK_Q"
}

# 두 조회 사이에 시각 차이가 변한 양의 범위. 출력: "하한 상한"
clock_delta() {
	awk -v a="$1" -v b="$2" 'BEGIN {
		split(a, x, " "); split(b, y, " ")
		printf "%.4f %.4f\n", (y[2] - y[4]) - (x[2] - x[1]), (y[2] - y[1]) - (x[2] - x[4]) }'
}

# 조회 한 번을 요약용으로: "걸린 시간(ms)/시각 차이 범위의 가운데(s)"
qfmt() { awk -v q="$1" 'BEGIN { split(q, x, " "); printf "%.1f/%.4f", (x[4] - x[1]) * 1000, x[2] - (x[1] + x[4]) / 2 }'; }

# 시작 전(20초): Docker 쪽을 CLK_PRE_N번 CLK_PRE_GAP초 간격으로 조회해 진단값을 적고, 같은 구간의 Windows 기록으로 판정한다.
# 돌려주는 값: 0 통과, 1 INVALID_TIMEBASE, 2 TIMEBASE_UNKNOWN
clock_preflight() {
	local k lo hi prev="" first="" qs="" pairs="" cum=n/a p0 p1 wn wcum wr
	p0=$EPOCHREALTIME
	for k in $(seq 1 "$CLK_PRE_N"); do
		[ "$k" -gt 1 ] && sleep "$CLK_PRE_GAP"
		if clock_query "preflight-$k"; then
			qs="$qs $(qfmt "$Q")"
			if [ -n "$prev" ]; then read -r lo hi <<<"$(clock_delta "$prev" "$Q")"; pairs="$pairs [$lo,$hi]"; fi
			[ -z "$first" ] && first=$Q
			prev=$Q
		else
			qs="$qs failed"; [ -n "$prev" ] && pairs="$pairs n/a"; prev=""
		fi
	done
	p1=$EPOCHREALTIME
	if [ -n "$first" ] && [ -n "$prev" ] && [ "$first" != "$prev" ]; then read -r lo hi <<<"$(clock_delta "$first" "$prev")"; cum="[$lo,$hi]"; fi
	sum "docker clock preflight (diagnostic, not a stop condition; $CLK_PRE_N queries ${CLK_PRE_GAP}s apart): queries (latency ms/offset mid s):$qs | offset change per neighbouring pair (s):$pairs | cumulative first->last (s): $cum"
	read -r wn wcum wr <<<"$(win_window "$p0" "$p1")"
	local v=ok
	if [ "$wn" -lt 2 ]; then v=TIMEBASE_UNKNOWN
	elif awk -v c="$wcum" -v th="$WIN_PRE_TH" 'BEGIN { if (c < 0) c = -c; exit !(c > th) }'; then v=INVALID_TIMEBASE; fi
	sum "windows clock preflight ($(awk -v a="$p0" -v b="$p1" 'BEGIN { printf "%.1f", b - a }')s): calendar-monotonic cumulative change ${wcum}s (threshold ${WIN_PRE_TH}s), range ${wr}s, n=$wn -> $v"
	case $v in ok) return 0 ;; INVALID_TIMEBASE) return 1 ;; *) return 2 ;; esac
}

# 한 실행 구간의 Docker 1초 간격 기록: Windows가 받은 시각이 [w0, w1] 안인 줄.
# 출력: "(달력-uptime)의 폭 줄수 (Docker-받은 시각)최소 중앙 최대". 줄이 둘보다 적으면 n/a.
clock_monitor_window() {
	gawk -v a="$1" -v b="$2" '
		NF == 3 && $1 >= a && $1 <= b {
			c = $2 - $3
			if (n == 0 || c < lo) lo = c
			if (n == 0 || c > hi) hi = c
			r[++n] = $2 - $1
		}
		END {
			if (n < 2) { printf "n/a %d n/a n/a n/a\n", n; exit }
			asort(r)
			printf "%.4f %d %.3f %.3f %.3f\n", hi - lo, n, r[1], r[int((n + 1) / 2)], r[n]
		}' "$CLOCK_MON"
}

# k6 직후: Windows 기록으로 판정한다(k6 구간 안의 (달력-경과) 폭). Docker 쪽은 직전·직후 조회와 1초 기록을 진단값으로 적는다.
# TB(ok, INVALID_TIMEBASE, TIMEBASE_UNKNOWN)와 결과 줄에 붙일 TBTXT를 남긴다. 둘 다 "목표 부하 미전달"과 다른 상태다.
clock_after() {
	local wn wcum wr lo hi dq mr mn r1 r2 r3
	read -r wn wcum wr <<<"$(win_window "$2" "$3")"
	TB=ok
	if [ "$wn" -lt 2 ]; then TB=TIMEBASE_UNKNOWN
	elif awk -v r="$wr" -v th="$WIN_RUN_TH" 'BEGIN { exit !(r > th) }'; then TB=INVALID_TIMEBASE; fi
	if [ -z "$CLK_PRE" ]; then dq="no query before k6"
	elif clock_query "$1-post"; then read -r lo hi <<<"$(clock_delta "$CLK_PRE" "$Q")"; dq="offset change before->after k6 [$lo,$hi]s"
	else dq="query after k6 failed"; fi
	read -r mr mn r1 r2 r3 <<<"$(clock_monitor_window "$2" "$3")"
	TBTXT="timebase=$TB (windows calendar-monotonic range ${wr}s th ${WIN_RUN_TH}s n=$wn) | docker clock (diagnostic): $dq; 1s record cal-uptime range ${mr}s n=$mn; docker minus windows-receive min/med/max=${r1}/${r2}/${r3}s"
}

clock_take_pre() { CLK_PRE=""; clock_query "$1-pre" && CLK_PRE=$Q; }

# 시계 기록 전체의 통계. 장치 합격 시험에서 문턱값을 정할 근거로 보고한다.
clock_overall() {
	[ -f "$CLOCK_WIN" ] && gawk 'NF == 2 { c = $1 - $2; if (n > 0) { d = c - p; if (d < 0) d = -d; if (d > mx) mx = d } if (n == 0 || c < lo) lo = c; if (n == 0 || c > hi) hi = c; n++; p = c }
		END { if (n == 0) { print "windows clock record: no lines"; exit } printf "windows clock record: n=%d calendar-monotonic range over the whole script=%.4fs, largest change between neighbouring lines=%.4fs (clock-win.txt)\n", n, hi - lo, mx }' "$CLOCK_WIN" >>"$SUM"
	[ -f "$CLOCK_Q" ] && gawk '/ latency=/ { match($0, /latency=([0-9.]+)/, m); l[++n] = m[1] }
		END { if (n == 0) { print "docker clock queries: none"; exit } asort(l); printf "docker clock queries (diagnostic): n=%d latency (H1-H0) min/median/max = %.4f/%.4f/%.4fs (clock-queries.txt)\n", n, l[1], l[int((n + 1) / 2)], l[n] }' "$CLOCK_Q" >>"$SUM"
	[ -f "$CLOCK_MON" ] && gawk 'NF == 3 { c = $2 - $3; if (n > 0) { d = c - p; if (d < 0) d = -d; if (d > mx) mx = d } if (n == 0 || c < lo) lo = c; if (n == 0 || c > hi) hi = c; n++; p = c }
		END { if (n == 0) { print "docker clock 1s record: no lines"; exit } printf "docker clock 1s record (diagnostic): n=%d cal-uptime range over the whole script=%.4fs, largest change between neighbouring lines=%.4fs (clock-monitor.txt)\n", n, hi - lo, mx }' "$CLOCK_MON" >>"$SUM"
}

clock_stop() {
	win_clock_stop
	[ -n "$CQ_PID" ] && kill "$CQ_PID" 2>/dev/null
	CQ_PID=""
	if [ "$CLOCK_STARTED" = yes ]; then
		CLOCK_STARTED=no
		docker rm -f "$CLOCK" >>"$LOG" 2>&1
		if docker inspect "$CLOCK" >/dev/null 2>&1; then
			sum "clock container $CLOCK: NOT removed (remove it by name, without -v)"
		else
			sum "clock container $CLOCK: removed by name (no -v)"
		fi
	fi
	[ -n "$CLOCK_MON_PID" ] && kill "$CLOCK_MON_PID" 2>/dev/null
	CLOCK_MON_PID=""
}

cleanup() {
	stop_samplers
	stop_app
	clock_overall
	clock_stop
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

# k6 한 번(Windows에서 직접 실행, ADR 0009). 마지막 인자가 yes면 요청별 기록(CSV)을 남긴다.
# 출력 경로는 저장소 루트에서 본 상대 경로로 준다(이 스크립트는 저장소 루트에서 돈다).
k6run() {
	local run=$1 mode=$2 train=$3 rate=$4 dur=$5 csv=$6
	local out=()
	[ "$csv" = yes ] && out=(--out "csv=$RUNDIR/$run.csv")
	echo "--- k6 $run mode=$mode train=$train rate=$rate duration=$dur" >>"$LOG"
	MSYS_NO_PATHCONV=1 K6_CSV_TIME_FORMAT=unix_micro BASE="http://127.0.0.1:$PORT" OUT="$RUNDIR" \
		MODE="$mode" TRAIN="$train" RATE="$rate" DURATION="$dur" PRE="$VUS" MAX="$VUS" RUN="$run" \
		"$K6_EXE" run -q "${out[@]}" perf/hold-creation.js >>"$LOG" 2>&1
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
		# 연결마다 한 줄: 시각|pid|pg_blocking_pids|state|대기 이벤트 형식|대기 이벤트|xact_start|state_change|쿼리 앞부분 80자
		docker exec "$DB" psql -U perf -d perf -AtF'|' -c "select extract(epoch from clock_timestamp()), pid, pg_blocking_pids(pid)::text, coalesce(state, '-'), coalesce(wait_event_type, '-'), coalesce(wait_event, '-'), coalesce(xact_start::text, '-'), coalesce(state_change::text, '-'), left(regexp_replace(coalesce(query, ''), '[|[:space:]]+', ' ', 'g'), 80) from pg_stat_activity where application_name = '$JDBC_APP'" >>"$1" 2>/dev/null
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

# app.log의 HikariCP debug 줄(표본용 실행에서만 켠다). 출력: 줄마다 "epoch 종류 waiting".
#   stats: 정리 작업(housekeeper)이 주기마다 남기는 "Pool stats" 줄
#   notadded: 연결을 더하는 스레드가 요청이 몰리면 요청마다 남기는 "Connection not added, stats" 줄(HikariCP 7.1, 9-2a 짧은 시험에서 확인)
# 로그 시각의 오프셋(+09:00 등)을 빼서 UTC epoch로 맞춘다.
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
		}' "$APPLOG"
}

# 한 실행 구간(k6 시작부터 끝까지)의 Pool stats waiting 최댓값, 중앙값, 줄 수와 Connection not added 줄 수
hikari_window() {
	hikari_lines | gawk -v a="$1" -v b="$2" '
		$1 >= a && $1 <= b && $2 == "stats" { v[++n] = $3 }
		$1 >= a && $1 <= b && $2 == "notadded" { na++ }
		END {
			if (n == 0) printf "waiting n/a (no pool-stats lines)"
			else { asort(v); printf "waiting max=%d median=%d n=%d", v[n], v[int((n + 1) / 2)], n }
			printf "; connection-not-added lines=%d", na + 0 }'
}

# 예열 한 번: 기록하지 않는 실행이지만 실제 응답 수와 시계 판정을 적는다.
warmup_run() {
	local run=$1 w0 w1 s bad
	wait_tw "$run"
	clock_take_pre "$run"
	w0=$EPOCHREALTIME
	k6run "$run" warmup 3 100 "$WARM" no || fail "$run" "k6 exited with an error (run.log)"
	w1=$EPOCHREALTIME
	clock_after "$run" "$w0" "$w1"
	printf '%s\t%s\t%s\n' "$run" "$w0" "$w1" >>"$RUNDIR/windows.tsv"
	s=$RUNDIR/$run-summary.txt
	[ -f "$s" ] || fail "$run" "k6 summary file missing"
	bad=$(( $(kv 5xx "$s") + $(kv timeout "$s") + $(kv conn "$s") + $(kv other "$s") ))
	sum "$run (train 3 holds and train 4 GETs alternately, 100/s, $WARM): 201=$(kv 201 "$s") 409=$(kv 409 "$s") 200=$(kv 200 "$s") errors=$bad (5xx=$(kv 5xx "$s") timeout=$(kv timeout "$s") conn=$(kv conn "$s") other=$(kv other "$s")) dropped=$(kv dropped "$s") | $TBTXT"
	[ "$TB" = ok ] || fail "$run" "$TB in the warmup (raw files kept)"
	say "$run done"
}

# 애플리케이션 시작. $1이 yes면 표본용 진단 설정(HikariPool debug 로그, 정리 작업 주기 1초)으로 띄운다.
# 진단 설정이 아니면 JAVA_TOOL_OPTIONS를 걸지 않는다(터미널에 남은 값도 지운다).
APP_ARGS="--server.port=$PORT --spring.datasource.url=jdbc:postgresql://localhost:15432/perf --spring.datasource.username=perf --spring.datasource.password=perf --reservation.expiration.enabled=false --reservation.recovery.enabled=false --reservation.hold-creation=$METHOD"
start_app() {
	local diag=$1 code=000
	for _ in $(seq 1 60); do [ -z "$(listen_pid)" ] && break; sleep 1; done
	[ -z "$(listen_pid)" ] || fail app-start "port $PORT is still in use (pid $(listen_pid))"
	reset_data || fail app-start "reset.sql failed"
	if [ "$diag" = yes ]; then
		JAVA_TOOL_OPTIONS="-Dcom.zaxxer.hikari.housekeeping.periodMs=$HIKARI_PERIOD_MS" ./gradlew :bootRun --args="$APP_ARGS --logging.level.com.zaxxer.hikari.pool.HikariPool=debug" >"$APPLOG" 2>&1 &
	else
		env -u JAVA_TOOL_OPTIONS ./gradlew :bootRun --args="$APP_ARGS" >"$APPLOG" 2>&1 &
	fi
	GRADLE_PID=$!
	for _ in $(seq 1 240); do
		code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 2 "http://localhost:$PORT/trains/4")
		[ "$code" = 200 ] && break
		kill -0 "$GRADLE_PID" 2>/dev/null || fail app-start "bootRun exited ($APPLOG)"
		sleep 1
	done
	[ "$code" = 200 ] || fail app-start "no 200 from GET /trains/4 within 240s"
	APP_PID=$(listen_pid)
	[ -n "$APP_PID" ] || fail app-start "cannot find the pid listening on $PORT"
	JAVA_VER=$(grep -m1 -oE 'using Java [0-9.]+' "$APPLOG" | cut -d' ' -f3)
	say "app up (pid $APP_PID, java ${JAVA_VER:-?}, hikari diagnostics=$diag)"
}

# 측정 한 번: 처리 중인 요청 확인 -> 초기화 -> 시계 조회 -> k6 -> 시계 판정 -> 처리 중인 요청 확인 -> 불변 조건 -> 가운데 구간.
# 결과 한 줄을 $RUNDIR/runs.tsv에 남기고 LINE에 담는다. 시계 판정이 ok가 아니면 그 줄을 요약에 적고 전체를 멈춘다(원본은 그대로 둔다).
measure() {
	local run=$1 mode=$2 train=$3 rate=$4 dur=$5
	drain || fail "$run" "requests still in progress after 120s before reset"
	reset_data || fail "$run" "reset.sql failed"
	wait_tw "$run"
	[ "$run" = sample ] && start_samplers
	clock_take_pre "$run"
	local w0 w1
	w0=$EPOCHREALTIME
	k6run "$run" "$mode" "$train" "$rate" "$dur" yes || { stop_samplers; fail "$run" "k6 exited with an error (run.log)"; }
	w1=$EPOCHREALTIME
	stop_samplers
	clock_after "$run" "$w0" "$w1"
	printf '%s\t%s\t%s\n' "$run" "$w0" "$w1" >>"$RUNDIR/windows.tsv"
	HIKARI=""
	[ "$run" = sample ] && HIKARI=" | hikari (diagnostic, this run only) $(hikari_window "$w0" "$w1")"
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
	# 보낸 시각 사이의 가장 긴 공백: 조사 신호이고 판정에는 쓰지 않는다.
	GAP=$(grep '^sends:' "$w" | grep -oE 'longest gap=[0-9.]+s at \+[0-9.]+s' | sed 's/longest gap=//')
	local valid=valid
	if [ "${HOLDS:-0}" -lt "${R201:-0}" ]; then valid=INVALID; INVALID="$INVALID $run(holds<201)"; fi
	local inv_s=ok
	[ "$VIOL" != 0 ] && inv_s="VIOLATION x$VIOL"
	# 버려진 반복이 하나라도 있으면 목표 부하를 전달하지 못한 것이다. 그 실행의 처리량과 응답 시간은 가상 사용자 수 제한 아래의 관측값이다(실험 5 문서 4절).
	local load="load delivered"
	[ "${RDROP:-0}" != 0 ] && load="LOAD NOT DELIVERED (dropped at $(dropped_at "$RUNDIR/$run.csv"); values observed under the ${VUS}-VU limit)"
	local tw="time-wait start=$TW_START waited=${TW_WAITED}s at-start=$TW_END"
	if [ "$mode" = get ]; then
		LINE="$run: 200=$R200 non200=$BAD (5xx=$R5XX timeout=$RTO conn=$RCONN other=$ROTHER) dropped=$RDROP | mid200=$(midrate 200 "$w")/s | 200 p50/p95/p99(ms)=$(pct 200 "$s") | conn first=${FCONN:--} | invariants=$inv_s | $valid | $load | $tw | send gap max=${GAP:-n/a} | $TBTXT"
	else
		LINE="$run: 201=$R201 409=$R409 bad=$BAD (5xx=$R5XX timeout=$RTO conn=$RCONN other=$ROTHER) dropped=$RDROP | mid 201=$(midrate 201 "$w")/s 409=$(midrate 409 "$w")/s | 201 p50/p95/p99(ms)=$(pct 201 "$s") | 409 p50/p95/p99(ms)=$(pct 409 "$s") | sellout k6=${SELL:--} server(reference only)=${SRVSELL:--} | conn first=${FCONN:--}$HIKARI | train$train holds=$HOLDS sold=$SOLD | invariants=$inv_s | $valid | $load | $tw | send gap max=${GAP:-n/a} | $TBTXT"
	fi
	printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$run" "$R201" "$R409" "$BAD" "$RDROP" \
		"$(midrate 201 "$w")" "$(midrate 409 "$w")" "${SELL:-}" "$(pct 201 "$s")" "$(pct 409 "$s")" "$SOLD" "$VIOL" "$valid" "${FCONN:-}" >>"$RUNDIR/runs.tsv"
	echo "$LINE" >>"$LOG"
	if [ "$TB" != ok ]; then
		sum "$LINE"
		fail "$run" "$TB (clock check; raw files kept in $RUNDIR; this is not LOAD NOT DELIVERED)"
	fi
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
say "run-all start ($KIND): results in $RUNDIR"
# k6를 가장 먼저 확인한다. 없거나 버전이 다르면 Docker와 측정용 DB를 건드리기 전에 멈춘다.
K6_EXE=$(command -v k6 2>/dev/null)
K6_VER_OUT=""
[ -n "$K6_EXE" ] && K6_VER_OUT=$("$K6_EXE" version 2>&1 | head -1)
CHANGED=$(git status --porcelain 2>/dev/null)
if [ -z "$CHANGED" ]; then TREE="clean"; else TREE="CHANGED ($(echo "$CHANGED" | wc -l) entries: $(echo "$CHANGED" | awk '{ print $NF }' | paste -sd' '))"; fi
sum "experiment 6 run-all  kind=$KIND  method=$METHOD  started=$(date '+%Y-%m-%d %H:%M:%S')  commit=$(git rev-parse --short HEAD 2>/dev/null)  working tree=$TREE"
case "$KIND" in
	full) sum "kind full: the measurement (values fixed in the script)" ;;
	short) sum "kind short: short trial to check control flow and outputs (values fixed in the script); numbers are not results" ;;
	rig-check) sum "kind rig-check: rig acceptance check, GET /trains/4 at 1000/s once for $DUR with $VUS VUs, clock checks on; pass = dropped 0, non-200 0, mid200 >= 950/s, clock check ok" ;;
esac
sum "k6: windows direct, ${K6_EXE:-not found}, version: ${K6_VER_OUT:-n/a} (required $K6_VERSION), target http://127.0.0.1:$PORT"
sum "trains: all 1,000 seats (1 target/uncontended, 3 warmup, 4 ceiling GET, 5 sold out from the start); no success-path limit run (ADR 0009)"
sum "changed from 8-2: k6 runs on Windows directly (8-2: k6 in Docker), so both methods are measured again on this rig and 8-2 absolute numbers are reference only; all trains 1,000 seats, so the warmup on train 3 mixes rejections (409) after about 1,000 successes; sold-out run added; clock checks added; HikariCP debug log and housekeeping ${HIKARI_PERIOD_MS}ms only in the sample section (the app is restarted for it), not in the result runs"
sum "lengths: main=$DUR ceiling-step=$STEP warmup=$WARM ceiling-cap=$CEIL_MAX/s"
sum "k6 VUs: pre=$VUS max=$VUS  between runs: wait until TIME_WAIT on :$PORT (both sides) < $TW_BELOW, max ${TW_MAX}s  tomcat: maxKeepAliveRequests=100 (default, not set)"
POOL=$(grep -m1 -oE 'maximum-pool-size: *[0-9]+' src/main/resources/application.yaml | grep -oE '[0-9]+$')
sum "hikari maximum-pool-size: ${POOL:-not set (HikariCP default 10)}$([ -n "$POOL" ] && echo ' (src/main/resources/application.yaml; not overridden by this script)')"
sum "clock checks (provisional thresholds, ADR 0009): stop conditions are on Windows - one process records calendar time and monotonic elapsed time (Stopwatch) every second; preflight 20s cumulative change of (calendar - monotonic) <= ${WIN_PRE_TH}s; within each k6 window its range <= ${WIN_RUN_TH}s. INVALID_TIMEBASE and TIMEBASE_UNKNOWN stop the script. Docker clock (container $CLOCK: queries Windows -> docker -> Windows over a channel opened once, before/after each k6 run, and a 1s record) is a diagnostic of the DB environment, not a stop condition."

[ -n "$K6_EXE" ] || fail preflight "k6 not found on PATH (install k6 $K6_VERSION for Windows)"
# Windows의 k6는 자기 이름을 k6.exe로 적는다(예: "k6.exe v2.4.0 (commit/…, go…, windows/amd64)").
echo "$K6_VER_OUT" | awk -v v="$K6_VERSION" 'NR == 1 && ($1 == "k6" || $1 == "k6.exe") && $2 == v { ok = 1 } END { exit !ok }' || fail preflight "k6 version is not $K6_VERSION ($K6_VER_OUT)"
# Windows 시계 기록을 먼저 띄운다. 시작 전 20초 판정이 이 기록을 쓴다.
win_clock_start || fail preflight "the windows clock process did not start (run.log)"
docker info >/dev/null 2>&1 || fail preflight "Docker is not running"
if docker inspect "$CLOCK" >/dev/null 2>&1; then fail preflight "a container named $CLOCK already exists (remove it by name, without -v, after checking it is the clock container)"; fi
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
# 시간 제한 설정은 읽기만 한다(값 뒤에 단위를 붙인다).
SETTINGS=$(pq "select string_agg(name || '=' || setting || coalesce(unit, ''), ' ' order by name) from pg_settings where name in ('fsync', 'synchronous_commit', 'wal_sync_method', 'log_statement', 'max_connections', 'statement_timeout', 'lock_timeout', 'deadlock_timeout', 'idle_in_transaction_session_timeout')")
sum "db: $(pq "select version()" | cut -d' ' -f1-2)  $SETTINGS"
echo "$SETTINGS" | grep -q 'fsync=on' || fail preflight "fsync is not on"
echo "$SETTINGS" | grep -q 'synchronous_commit=on' || fail preflight "synchronous_commit is not on"
echo "$SETTINGS" | grep -q 'log_statement=none' || fail preflight "log_statement is not none"
[ -z "$(listen_pid)" ] || fail preflight "port $PORT is already in use (pid $(listen_pid))"

# 시계 컨테이너: 주 프로세스가 1초 간격 기록을 내보내고, 같은 컨테이너에 조회 채널을 연다.
MSYS_NO_PATHCONV=1 docker run -d --name "$CLOCK" --tmpfs /var/lib/postgresql --entrypoint sh "$CLOCK_IMAGE" -c "$CLOCK_LOOP" >>"$LOG" 2>&1 || fail preflight "docker run $CLOCK failed"
CLOCK_STARTED=yes
sum "clock container $CLOCK: image $CLOCK_IMAGE, volume mounts: $(docker inspect -f '{{range .Mounts}}{{.Type}}:{{.Name}} {{end}}' "$CLOCK" 2>/dev/null | sed 's/ *$//;s/^$/none/')"
{ docker logs -f "$CLOCK" 2>>"$LOG" | while read -r g u; do echo "$EPOCHREALTIME $g $u"; done >>"$CLOCK_MON"; } &
CLOCK_MON_PID=$!
coproc CQ { MSYS_NO_PATHCONV=1 docker exec -i "$CLOCK" sh -c "$CLOCK_SERVE" 2>>"$LOG"; }
# 채널을 연 뒤 첫 조회는 연결을 맺느라 늦다(9-2a에서 약 0.26초). 판정에 넣지 않고 기록만 한다.
clock_query channel-open || fail preflight "the clock channel to $CLOCK did not answer"
read -r _ _ VM_UP _ <<<"$Q"
sum "docker vm uptime at the first clock query: ${VM_UP}s ($(awk -v u="$VM_UP" 'BEGIN { printf "%.1f h", u / 3600 }'))"
clock_preflight
case $? in
	0) say "clock preflight passed" ;;
	1) fail preflight "INVALID_TIMEBASE in the windows clock preflight (the measurement was not started)" ;;
	*) fail preflight "TIMEBASE_UNKNOWN in the windows clock preflight (the measurement was not started)" ;;
esac
say "preflight ok"

# ---------------------------------------------------------------- 애플리케이션과 예열
start_app no
sum "app: java=${JAVA_VER:-unknown} hikari diagnostics=off (no HikariPool debug, no JAVA_TOOL_OPTIONS)"
sum ""
sum "== 0. warmup (not recorded as results)"
warmup_run warmup

# ---------------------------------------------------------------- 장치 합격 시험
if [ "$KIND" = rig-check ]; then
	sum ""
	sum "== rig check (GET /trains/4, train 4, 1000/s, $DUR, $VUS VUs)"
	measure rig-1000 get 4 1000 "$DUR"
	sum "$LINE"
	mid=$(midrate 200 "$RUNDIR/rig-1000-window.txt")
	why=""
	[ "$RDROP" != 0 ] && why="$why dropped=$RDROP"
	[ "$BAD" != 0 ] && why="$why non200=$BAD"
	awk -v m="${mid:-0}" 'BEGIN { exit !(m < 950) }' && why="$why mid200=${mid:-n/a}/s<950/s"
	sum "rig check: $([ -z "$why" ] && echo pass || echo "FAIL:$why") (clock check ok; a clock failure would have stopped the script above)"
	stop_app
	sum ""
	sum "invalid repetitions:${INVALID:- none}"
	sum "completed: yes  finished=$(date '+%Y-%m-%d %H:%M:%S')"
	FINAL="run-all: finished - summary: $SUM"
	say "all done"
	exit 0
fi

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
sum ""
sum "== 2. uncontended (train 1, 100/s, $DUR)"
measure calm hold 1 100 "$DUR"
sum "$LINE"
say "uncontended done"

# ---------------------------------------------------------------- 3. 목표 장면 3번
# 넘칠 수 있는 실행(목표 장면, 처음부터 매진, 표본용 실행)은 버려진 반복이 나와도 기록하고 다음 실행으로 넘어간다.
sum ""
sum "note: in the runs that can overload (sections 3-5) dropped iterations are recorded and the script moves on. Their numbers are observations under the ${VUS}-VU limit."
sum "== 3. target scene (train 1, 1000/s, $DUR) x3"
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

# ---------------------------------------------------------------- 4. 처음부터 매진
# 잔여 0인 열차 5에 거절 경로만 보낸다. 201은 0건이어야 한다(어긋나면 그대로 적는다).
sum ""
sum "== 4. sold out from the start (train 5: 0 available, 1,000 ACTIVE holds; 1000/s, $DUR; values observed under the ${VUS}-VU limit)"
measure soldout hold 5 1000 "$DUR"
sum "$LINE"
so=""
[ "${R201:-0}" != 0 ] && so="$so NOT OK (201=$R201)"
{ [ "${HOLDS:-}" != 1000 ] || [ "${SOLD:-}" != 1000 ]; } && so="$so NOT OK (train5 holds=${HOLDS:-?} sold=${SOLD:-?}, expected 1000/1000)"
sum "sold-out check (201=0, train5 holds=1000 sold=1000):${so:- ok}"
say "sold-out done (201=$R201 409=$R409 bad=$BAD dropped=$RDROP)"

# ---------------------------------------------------------------- 5. 표본용 실행 (진단)
# 애플리케이션을 내리고 HikariCP 진단 설정으로 다시 띄운 뒤, 초기화와 예열을 같은 절차로 다시 하고 돌린다.
# 풀 대기 값과 Connection not added 줄 수는 이 실행의 진단값이다. 앞선 실행의 값이 아니다.
drain || fail sample-restart "requests still in progress after 120s before the restart"
stop_app
APPLOG=$RUNDIR/app-sample.log
start_app yes
sum ""
sum "== 5. sample run (diagnostic): app restarted with HikariPool debug log and housekeeping ${HIKARI_PERIOD_MS}ms (JAVA_TOOL_OPTIONS on that gradlew command only); java=${JAVA_VER:-unknown}; log $APPLOG"
warmup_run sample-warmup
# 정리 작업 주기가 실제로 적용됐는지: 두 번째 예열이 끝날 때까지 app-sample.log에 남은 Pool stats 줄의 간격(중앙값)
HK=$(hikari_lines | gawk '$2 == "stats" { if (n > 0) d[n] = $1 - p; p = $1; n++ } END { if (n < 2) { print "n/a"; exit } m = asort(d); printf "%.2f %d", d[int((m + 1) / 2)], n }')
if [ "$HK" = n/a ]; then
	sum "hikari pool stats: fewer than 2 lines in $APPLOG -> pool wait NOT observed in this run"
else
	set -- $HK
	applied=no; awk -v m="$1" -v p="$HIKARI_PERIOD_MS" 'BEGIN { exit !(m <= p / 1000 * 1.5) }' && applied=yes
	sum "hikari pool stats: median interval ${1}s over $2 lines until the second warmup end (requested ${HIKARI_PERIOD_MS}ms) -> period applied=$applied"
fi
sum "sample run (train 1, 1000/s, $DUR; pg_stat_activity per connection and :$PORT connections every second; the pg_stat_activity sampler calls docker exec every second during this run; numbers of this run are diagnostics, not results)"
measure sample hold 1 1000 "$DUR"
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
		# 연결마다 한 줄: 시각|pid|pg_blocking_pids|state|대기 이벤트 형식|대기 이벤트|xact_start|state_change|쿼리
		split($0, f, "|")
		sec = second(f[1]); key = f[4] " " f[5] "/" f[6]
		if (!((sec, key) in cnt)) keys[sec] = keys[sec] SUBSEP key
		cnt[sec, key]++
		if (!(sec in seen)) { seen[sec] = 1; ns++ }
		agg[key]++
		if (f[3] != "{}") { blk[sec]++; nblk++ }
		if (f[6] ~ /^MultiXact/) { mx_n++; mx_ev[f[6]]++ }
		next
	}
	ARGIND == 3 { nc++; ct[nc] = $1; cl[nc] = $0; next }
	END {
		for (sec in keys) { n = split(substr(keys[sec], 2), kk, SUBSEP); for (i = 1; i <= n; i++) pg[sec] = pg[sec] kk[i] "=" cnt[sec, kk[i]] " " }
		mb = 0; for (sec in blk) if (blk[sec] > mb) mb = blk[sec]
		printf "connections with non-empty pg_blocking_pids: %d connection-samples, max %d in one sample\n", nblk, mb
		if (mx_n > 0) { printf "MultiXact wait events: seen, %d connection-samples (", mx_n; for (e in mx_ev) printf " %s=%d", e, mx_ev[e]; print " )" }
		else print "MultiXact wait events: not seen"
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
}
main "$@"
