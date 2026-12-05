#!/usr/bin/env bash
# 실험 7(ADR 0010) 10단계의 측정 전체를 사람 손 없이 한 번에 돌린다. 틀은 실험 5(ADR 0008), 실험 6(ADR 0009)의 것이다.
# 사용(Git Bash, 저장소 루트): bash perf/run-all.sh <pessimistic-lock|conditional-update|redis> [short|rig-check]
#   첫 인자는 선점 생성 방식이다. 애플리케이션에 --reservation.hold-creation=<방식>으로 넘긴다.
#     redis면 측정용 Redis(perf-redis, 127.0.0.1:16379)의 주소도 넘기고, 반복마다 perf/redis-rebuild.sh로 재고를 재구성한다.
#   둘째 인자가 없으면 본 측정이다. 본 측정은 작업 트리가 깨끗하지 않으면 시작하지 않는다. short와 rig-check는 경고만 찍는다.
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
# 본 측정의 순서: 시작 전 확인(시계 검사, 측정용 Redis 검사 포함) -> [시작, 예열 -> 천장 -> 종료 확인과 최종 검사]
#   -> [다시 시작, 예열 -> 몰리지 않을 때 -> 종료 확인과 최종 검사] -> 목표 장면 3번(각각 같은 괄호) -> 처음부터 매진(같은 괄호)
#   -> [HikariCP 진단 설정으로 다시 시작, 예열 -> 표본용 실행 -> 종료 확인과 최종 검사]
# 실험 7에서 달라진 것(ADR 0010 "10단계의 측정", 로드맵 10-2의 조건):
#   - 쓰기가 있는 실행(몰리지 않을 때, 목표 장면, 처음부터 매진, 표본용 실행)마다 애플리케이션을 내렸다가 다시 띄운다. 천장(GET만)은 시작 한 번 뒤 단계를 잇는다.
#   - 한 반복의 끝: 부하 종료 -> 요청 정리(drain) -> 애플리케이션 종료 -> 실제 프로세스 종료와 기존 DB 세션·Redis 연결의 종료 확인
#     (perf/redis-rebuild.sh check) -> 최종 S·R·Δ와 불변 조건의 기록과 판정. 다음 반복의 처음: 종료 확인 -> reset.sql -> (redis) 재구성 -> 시작 -> 예열.
#     drain은 PostgreSQL 연결만 보므로 최종 값은 종료를 확인한 뒤에 읽는다. 종료를 확인하지 못하면 최종 검사를 끝낸 것으로 하지 않고 멈춘다.
#   - 세 방식 모두 측정용 Redis를 띄워 두고 시작 전에 설정을 검사한다. redis 방식만 그 Redis를 쓴다.
#   - 재시작마다 애플리케이션 로그를 따로 남긴다(app-<반복>.log). 원인 로그는 실행 번호별 사건 수로 센다.
# 8-2의 측정 2(성공 경로의 한계)는 하지 않는다(ADR 0009).
# 표준 출력에는 진행 상황만 한 줄씩 찍고, 자세한 출력은 결과 폴더의 run.log와 app-*.log로 보낸다.
# 측정용 DB의 설정은 바꾸지 않는다. 설정은 읽어서 요약 파일에 적기만 한다. 측정용 Redis도 설정을 읽어 검사만 한다.
# 측정용 DB 컨테이너와 볼륨은 지우지 않는다(작업 규칙 9절). 측정용 Redis(perf-redis)는 없으면 만들고 지우지 않는다(볼륨 없음, ADR 0010).
# 시계 컨테이너(perf-clock)는 이 스크립트가 만들고 이름으로 지운다.
# 본문 전체를 함수로 감싼다. bash는 스크립트를 읽어 가며 실행하므로, 도는 중에 파일이 바뀌면 그 실행이 깨진다. 함수는 호출 전에 끝까지 읽힌다.
main() {
set -u

METHOD=${1:-}
KIND=${2:-full}
usage() { echo "usage: bash perf/run-all.sh <pessimistic-lock|conditional-update|redis> [short|rig-check]" >&2; exit 2; }
case "$METHOD" in
	pessimistic-lock | conditional-update | redis) ;;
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
# 측정용 Redis(ADR 0010): 이름, 이미지(태그 고정), 포트. 지속성을 끄고 /data에 tmpfs를 붙여 볼륨을 두지 않는다.
REDIS=perf-redis
REDIS_IMAGE=redis:8.0
REDIS_PORT=16379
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

# 불변 조건 위반: 위반 행을 요약에 그대로 적고 멈춘다. 어긋난 데이터를 남기려고 초기화 SQL과 재구성은 돌리지 않는다.
# Redis의 재고 키가 없거나 정수가 아니거나 읽기에 실패한 것도 0으로 바꾸지 않고 위반 행으로 적어 여기서 멈춘다.
# 애플리케이션은 cleanup이 내린다. 측정용 DB 컨테이너와 볼륨, 측정용 Redis는 그대로 둔다.
stop_violation() {
	local kept="DB를 초기화하지 않았다"
	[ "$METHOD" = redis ] && kept="DB를 초기화하지 않았고 Redis를 재구성하지 않았다"
	trap - INT TERM
	sum ""
	sum "STOPPED at: $1"
	sum "invariant violation rows (perf/invariants*.sql output and Redis check, as returned):"
	grep '^violation' "$2" >>"$SUM"
	sum "불변 조건 위반으로 멈췄다. $kept"
	sum "completed: no"
	say "STOPPED at $1: invariant violation"
	FINAL="run-all: stopped at $1 - 불변 조건 위반으로 멈췄다. $kept - summary: $SUM"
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

# ---------------------------------------------------------------- 반복의 끝과 처음(실험 7)
# 측정용 Redis에 명령 하나. 오류 응답도 실패로 돌려준다(-e). 줄 끝의 CR을 지운다.
rq() {
	local o
	o=$(MSYS_NO_PATHCONV=1 docker exec "$REDIS" redis-cli -e "$@" 2>>"$LOG") || return 1
	printf '%s\n' "$o" | tr -d '\r'
}

# Redis 방식의 최종 상태를 한 번에 읽는다. 인자: 열차 ID들, 마지막 인자는 실행 기록을 따로 셀 목표 열차.
# 열차마다 재고 키의 값(없으면 MISSING, 문자열이 아니면 WRONGTYPE), seat:valid, 실행 기록의 상태별 수(전체 열차와 목표 열차), 반환 표시 수, 키 수.
# 스크립트 안의 명령이 오류를 내면(예: 실행 기록 키가 해시가 아님) 전체가 실패한다. 실패를 0으로 읽지 않는다.
RS_LUA="local out = {}
local target = ARGV[#ARGV]
for i = 1, #ARGV - 1 do
	local k = 'seat:stock:' .. ARGV[i]
	local t = redis.call('TYPE', k)['ok']
	if t == 'string' then out[#out + 1] = 'R ' .. ARGV[i] .. ' ' .. redis.call('GET', k)
	elseif t == 'none' then out[#out + 1] = 'R ' .. ARGV[i] .. ' MISSING'
	else out[#out + 1] = 'R ' .. ARGV[i] .. ' WRONGTYPE:' .. t end
end
local v = redis.call('GET', 'seat:valid')
out[#out + 1] = 'seat:valid ' .. (v or 'MISSING')
local all = {RESERVED = 0, UNDONE = 0, OTHER = 0}
local tgt = {RESERVED = 0, UNDONE = 0, OTHER = 0}
for _, k in ipairs(redis.call('KEYS', 'seat:exec:*')) do
	local f = redis.call('HMGET', k, 'train', 'state')
	local s = f[2]
	if s ~= 'RESERVED' and s ~= 'UNDONE' then s = 'OTHER' end
	all[s] = all[s] + 1
	if f[1] == target then tgt[s] = tgt[s] + 1 end
end
out[#out + 1] = 'exec all-trains RESERVED=' .. all.RESERVED .. ' UNDONE=' .. all.UNDONE .. ' OTHER=' .. all.OTHER
out[#out + 1] = 'exec train-' .. target .. ' RESERVED=' .. tgt.RESERVED .. ' UNDONE=' .. tgt.UNDONE .. ' OTHER=' .. tgt.OTHER
out[#out + 1] = 'released all-trains=' .. #redis.call('KEYS', 'seat:released:*')
out[#out + 1] = 'keys total=' .. redis.call('DBSIZE')
return out"

# Redis 방식의 R 검사: invariants-redis.sql의 열차별 줄(T, S)과 Redis의 R을 맞춘다. 결과는 같은 파일에 덧붙인다.
#   "stock train <id>: T= S= R= delta=" 줄과, 어긋나면 "violation R: ..." 줄. 키가 없거나 정수가 아니거나 읽지 못하면 위반이다.
redis_check() {
	local inv=$1 train=$2 ids out id t s r
	ids=$(grep -oE '^train [0-9]+:' "$inv" | grep -oE '[0-9]+' | paste -sd' ')
	if [ -z "$ids" ]; then echo "violation R: no train rows to check" >>"$inv"; return; fi
	# shellcheck disable=SC2086
	if ! out=$(rq EVAL "$RS_LUA" 0 $ids "$train"); then
		echo "violation R: could not read the Redis state (redis-cli failed; see run.log); not read as 0" >>"$inv"
		return
	fi
	echo "$out" | sed '/^$/d; s/^/redis: /' >>"$inv"
	while read -r id t s; do
		r=$(echo "$out" | awk -v i="$id" '$1 == "R" && $2 == i { print $3; exit }')
		if ! [[ "$r" =~ ^-?[0-9]+$ ]]; then
			echo "violation R: train $id stock key ${r:-not returned} (not read as 0)" >>"$inv"
			continue
		fi
		echo "stock train $id: T=$t S=$s R=$r delta=$((t - s - r))" >>"$inv"
		if [ "$r" -lt 0 ] || [ "$r" -gt $((t - s)) ]; then echo "violation R: train $id R=$r outside 0..T-S=$((t - s))" >>"$inv"; fi
	done < <(grep -E '^train [0-9]+: ' "$inv" | sed -E 's/^train ([0-9]+):.*, T=([0-9]+), S=(-?[0-9]+)$/\1 \2 \3/')
}

# DB 쪽 불변 조건. 방식이 redis면 invariants-redis.sql(I1 대신 S의 범위), 아니면 invariants.sql.
db_invariants() {
	local run=$1 inv=$2 f=perf/invariants.sql
	[ "$METHOD" = redis ] && f=perf/invariants-redis.sql
	docker exec -i "$DB" psql -U perf -d perf -Atq -v ON_ERROR_STOP=1 <"$f" >"$inv" 2>>"$LOG" || fail "$run" "$(basename "$f") failed; the invariant check was not done"
}

# 애플리케이션 종료 뒤 기존 작업이 끝났는지(ADR 0010 재구성 A, B, C). 출력은 결과 폴더에 둔다.
# 초기화·재구성 SQL이나 Redis 변경 명령은 실행하지 않는다. 남은 DB 세션은 종료할 수 있으며, 진행 중인 트랜잭션의 결과에 영향을 줄 수 있다.
# 반복의 처음 쪽에서는 뒤에 초기화가 오므로 출력 파일에만 남긴다. 반복의 끝 쪽은 end_segment가 건수를 요약에 옮긴다.
quiesce() {
	local run=$1 file=$2 pid=${3:-}
	bash perf/redis-rebuild.sh check ${pid:+--app-pid "$pid"} >"$file" 2>&1
}

# 쓰기가 있는 반복의 끝: 요청 정리 -> 애플리케이션 종료 -> 종료 확인 -> 최종 S·R·Δ와 불변 조건의 기록 -> 판정.
# 종료를 확인하지 못하면 최종 검사를 끝낸 것으로 하지 않고 멈춘다. 위반이면 데이터를 그대로 두고 멈춘다.
# END_TXT에 단계별 걸린 시간을 남긴다.
end_segment() {
	local run=$1 train=$2 pid=$APP_PID t0 t1 t2 t3 t4 tline inv=$RUNDIR/$1-invariants.txt
	t0=$EPOCHREALTIME
	if ! drain; then
		INVALID="$INVALID $run(not drained)"
		fail "$run" "requests still in progress 120s after k6 ended; repetition invalid"
	fi
	t1=$EPOCHREALTIME
	stop_app
	t2=$EPOCHREALTIME
	if ! quiesce "$run" "$RUNDIR/$run-end-check.txt" "$pid"; then
		INVALID="$INVALID $run(end not confirmed)"
		fail "$run" "could not confirm that the application, its DB sessions and Redis connections ended ($(tail -1 "$RUNDIR/$run-end-check.txt")); the final invariant check was not done"
	fi
	# 종료 확인이 끝낸 세션의 건수. xact_start가 있던 세션을 끝냈으면 "종료 개입"을 표시한다.
	# 자동으로 무효로 하지 않고 중앙값에서도 빼지 않는다(k6가 끝난 뒤라 처리량·지연과 무관). 표시는 이 반복의 최종 S·R·Δ를 읽을 때 쓴다.
	tline=$(grep '^rebuild: B terminated: ' "$RUNDIR/$run-end-check.txt" | tail -1)
	[[ "$tline" =~ requested=([0-9]+)\ with-xact=([0-9]+)\ remaining=0 ]] || fail "$run" "end check output has no session termination count line (got '${tline:-none}')"
	TERM_TXT="end-check terminated=${BASH_REMATCH[1]} with-xact=${BASH_REMATCH[2]}"
	[ "${BASH_REMATCH[2]}" -gt 0 ] && TERM_TXT="$TERM_TXT TERMINATION INTERVENTION (a session with an open transaction was terminated; read this repetition's final S/R/delta with that in mind)"
	t3=$EPOCHREALTIME
	db_invariants "$run" "$inv"
	[ "$METHOD" = redis ] && redis_check "$inv" "$train"
	grep -q '^violation' "$inv" && stop_violation "$run" "$inv"
	t4=$EPOCHREALTIME
	END_TXT="$(awk -v a="$t0" -v b="$t1" -v c="$t2" -v d="$t3" -v e="$t4" 'BEGIN { printf "end: drain=%.1fs stop=%.1fs end-check=%.1fs final-read=%.1fs", b - a, c - b, d - c, e - d }') $TERM_TXT"
	say "$run end checked ($END_TXT)"
}

# 시작 뒤 확인: (1) 연결 이름 train-reservation의 세션이 1행 이상이다(drain과 재구성 B가 쓰는 이름이 실제로 붙는다).
# (2) GET /trains/1, /trains/5의 잔여가 DB에서 계산한 T - S와 같다(ADR 0010 재구성 G. DB 방식에서는 I1과 같은 값이다).
app_checks() {
	local label=$1 n t exp body got
	n=$(pq "select count(*) from pg_stat_activity where application_name = '$JDBC_APP'")
	if ! [[ "$n" =~ ^[0-9]+$ ]] || [ "$n" -lt 1 ]; then
		fail "$label" "no DB session named $JDBC_APP after the start (got '${n:-}'); drain and redis-rebuild.sh B would not see the application"
	fi
	for t in 1 5; do
		exp=$(pq "select t.total_seats - coalesce(sum(h.seats) filter (where h.status in ('ACTIVE', 'PAYING', 'CONFIRMED')), 0) from train t left join hold h on h.train_id = t.id where t.id = $t group by t.total_seats")
		body=$(curl -s --max-time 5 "http://127.0.0.1:$PORT/trains/$t")
		got=$(echo "$body" | grep -oE '"availableSeats":-?[0-9]+' | cut -d: -f2)
		if [ -z "$exp" ] || [ "$got" != "$exp" ]; then fail "$label" "GET /trains/$t returned '${body:-nothing}', expected availableSeats=${exp:-?} (T - S)"; fi
	done
	APPCHK="sessions named $JDBC_APP=$n, GET /trains/1 and /trains/5 = T - S"
}

# 반복의 처음: 종료 확인 -> reset.sql -> (redis) 재구성 -> 시작 -> 시작 뒤 확인 -> 예열. 걸린 시간을 요약에 한 줄로 적는다.
# 종료 확인을 reset.sql보다 먼저 한다(첫 시작에서도). 재구성 출력은 결과 폴더의 <반복>-rebuild.txt에 둔다.
fresh_app() {
	local label=$1 warm=$2 diag=$3 t0 t1 t2 t3 t4 t5 t6 rb="-"
	t0=$EPOCHREALTIME
	quiesce "$label" "$RUNDIR/$label-start-check.txt" || fail "$label" "existing work did not end before the reset ($(tail -1 "$RUNDIR/$label-start-check.txt"))"
	t1=$EPOCHREALTIME
	reset_data || fail "$label" "reset.sql failed"
	t2=$EPOCHREALTIME
	if [ "$METHOD" = redis ]; then
		bash perf/redis-rebuild.sh rebuild >"$RUNDIR/$label-rebuild.txt" 2>&1 || fail "$label" "redis-rebuild.sh refused ($(tail -1 "$RUNDIR/$label-rebuild.txt"))"
		rb=$(tail -1 "$RUNDIR/$label-rebuild.txt")
	fi
	t3=$EPOCHREALTIME
	start_app "$diag" "$RUNDIR/app-$label.log"
	t4=$EPOCHREALTIME
	app_checks "$label"
	t5=$EPOCHREALTIME
	warmup_run "$warm"
	t6=$EPOCHREALTIME
	RESTART_TXT=$(awk -v a="$t0" -v b="$t1" -v c="$t2" -v d="$t3" -v e="$t4" -v f="$t5" -v g="$t6" -v m="$METHOD" 'BEGIN {
		printf "start-check=%.1fs reset=%.1fs rebuild=%s start=%.1fs checks=%.1fs warmup=%.1fs total=%.1fs", b - a, c - b, (m == "redis" ? sprintf("%.1fs", d - c) : "-"), e - d, f - e, g - f, g - a }')
	sum "restart $label (pid $APP_PID, log $(basename "$APPLOG")): $RESTART_TXT | $APPCHK | rebuild: $rb"
	say "$label restarted ($RESTART_TXT)"
}

# 요청별 기록(CSV)에서 500과 503의 수. metric_name=http_req_duration 행만 센다. 출력: "500의 수 503의 수"
count_status() {
	gawk -F, 'NR == 1 { for (i = 1; i <= NF; i++) c[$i] = i; next }
		$c["metric_name"] == "http_req_duration" { if ($c["status"] == "500") a++; else if ($c["status"] == "503") b++ }
		END { printf "%d %d\n", a, b }' "$1"
}

# 원인 로그의 사건 수(한 반복의 애플리케이션 로그). 줄 수가 아니라 실행 번호(또는 선점 번호)별 사건 수로 센다.
# 스택 트레이스와 같은 사건의 거듭된 줄은 세지 않는다. 운영 로그의 문구가 아니라 로거 이름, 수준, 영문 표지로 가른다(로그의 문자 인코딩에 기대지 않는다).
#   RedisHoldCreator ERROR + beforeCommit=           -> outcome-unknown (완료 기록이 든 결과 불명)
#   RedisHoldCreator ERROR + (결과 이름)              -> unexpected (예상 밖 결과: 확보 또는 되돌림)
#   RedisHoldCreator ERROR 그 밖                      -> undo-failed (되돌림 실패)
#   RedisHoldCreator WARN + 스택이 따라옴             -> reserve-unknown (확보 결과 불명), 따라오지 않음 -> undo-untrusted
#   RedisSeatStore ERROR + 스택이 따라옴              -> trust-delete-failed (신뢰 표시 삭제 실패), 따라오지 않음 -> trust-deleted
#   RedisSeatStock WARN/ERROR                         -> release-failed (커밋 뒤 반환이 반영되지 않음, 선점 번호별)
#   dispatcherServlet ERROR                           -> dispatcher-error (처리되지 않은 예외의 응답, 줄마다)
# 구간: 애플리케이션 시작부터 본 측정 k6 시작(w0) 전까지가 warmup, 그 뒤 애플리케이션 종료까지가 main이다.
causes() {
	gawk -v w0="$2" '
		function epoch(ts,   t, e, off) {
			if (!match(ts, /^([0-9]+)-([0-9]+)-([0-9]+)T([0-9]+):([0-9]+):([0-9]+)(\.[0-9]+)?([+-])([0-9]+):([0-9]+)$/, t)) return -1
			e = mktime(t[1] " " t[2] " " t[3] " " t[4] " " t[5] " " t[6], 1) + (t[7] == "" ? 0 : t[7])
			off = (t[9] * 3600 + t[10] * 60) * (t[8] == "+" ? 1 : -1)
			return e - off
		}
		function rec(c, s, k) { if (k == "") k = "line" NR; if (!((c, s, k) in seen)) { seen[c, s, k] = 1; n[c, s]++ } }
		function settle(stack) { if (pc != "") { rec(stack ? pc : pn, ps, pk); pc = "" } }
		{
			head = ($0 ~ /^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T/)
			settle(!head)
			if (!head) next
			if ($2 != "WARN" && $2 != "ERROR") next
			e = epoch($1); seg = (e >= w0) ? "main" : "warmup"
			key = ""
			if (match($0, /execution=([0-9a-f-]+)/, m)) key = m[1]
			else if (match($0, /hold=([0-9]+)/, m)) key = "hold" m[1]
			if ($0 ~ /RedisHoldCreator/) {
				if ($2 == "ERROR" && $0 ~ /beforeCommit=/) rec("outcome-unknown", seg, key)
				else if ($2 == "ERROR" && $0 ~ /\((AlreadyUndone|ArgumentMismatch|NoRecord|NoStockKey)\)/) rec("unexpected", seg, key)
				else if ($2 == "ERROR") rec("undo-failed", seg, key)
				else { pc = "reserve-unknown"; pn = "undo-untrusted"; ps = seg; pk = key }
			} else if ($0 ~ /RedisSeatStore/) { pc = "trust-delete-failed"; pn = "trust-deleted"; ps = seg; pk = "line" NR }
			else if ($0 ~ /RedisSeatStock/) rec("release-failed", seg, key)
			else if ($2 == "ERROR" && $0 ~ /dispatcherServlet/) rec("dispatcher-error", seg, "line" NR)
		}
		END {
			settle(0)
			split("outcome-unknown reserve-unknown undo-failed undo-untrusted unexpected trust-deleted trust-delete-failed release-failed dispatcher-error", c, " ")
			for (j = 1; j <= 2; j++) {
				s = (j == 1 ? "main" : "warmup")
				printf "%s%s:", (j > 1 ? "; " : ""), s
				for (i = 1; i <= 9; i++) printf " %s=%d", c[i], n[c[i], s] + 0
			}
			printf "\n"
		}' "$1"
}

# 측정용 Redis의 시작 전 검사(세 방식 모두, ADR 0010 "10단계의 측정"). 없으면 만든다. 하나라도 어긋나면 멈춘다.
redis_preflight() {
	local st img imgid ver pol save aof mounts tmpfs mnt port created=""
	st=$(docker inspect -f '{{.State.Running}}' "$REDIS" 2>/dev/null)
	if [ -z "$st" ]; then
		say "creating $REDIS ($REDIS_IMAGE, 127.0.0.1:$REDIS_PORT, /data on tmpfs, no volume, persistence off, noeviction)"
		MSYS_NO_PATHCONV=1 docker run -d --name "$REDIS" -p "127.0.0.1:$REDIS_PORT:6379" --tmpfs /data "$REDIS_IMAGE" \
			redis-server --save '' --appendonly no --maxmemory-policy noeviction >>"$LOG" 2>&1 || fail preflight "docker run $REDIS failed"
		created=" (created by this run)"
	elif [ "$st" != true ]; then
		say "starting $REDIS (it comes up empty: persistence is off)"
		docker start "$REDIS" >>"$LOG" 2>&1 || fail preflight "docker start $REDIS failed"
	fi
	for _ in $(seq 1 30); do [ "$(rq PING 2>/dev/null)" = PONG ] && break; sleep 1; done
	[ "$(rq PING 2>/dev/null)" = PONG ] || fail preflight "$REDIS does not answer PING"
	img=$(docker inspect -f '{{.Config.Image}}' "$REDIS" 2>>"$LOG")
	[ "$img" = "$REDIS_IMAGE" ] || fail preflight "$REDIS uses image '$img', not $REDIS_IMAGE"
	imgid=$(docker inspect -f '{{.Image}}' "$REDIS" 2>>"$LOG")
	ver=$(rq INFO server | grep -m1 '^redis_version:' | cut -d: -f2)
	[ -n "$ver" ] || fail preflight "cannot read redis_version from $REDIS"
	pol=$(rq CONFIG GET maxmemory-policy) || fail preflight "CONFIG GET maxmemory-policy failed"
	[ "$(echo "$pol" | sed -n 2p)" = noeviction ] || fail preflight "$REDIS maxmemory-policy is '$(echo "$pol" | sed -n 2p)', not noeviction"
	save=$(rq CONFIG GET save) || fail preflight "CONFIG GET save failed"
	{ [ "$(echo "$save" | sed -n 1p)" = save ] && [ -z "$(echo "$save" | sed -n 2p)" ]; } || fail preflight "$REDIS save is '$(echo "$save" | sed -n 2p)', not empty"
	aof=$(rq CONFIG GET appendonly) || fail preflight "CONFIG GET appendonly failed"
	[ "$(echo "$aof" | sed -n 2p)" = no ] || fail preflight "$REDIS appendonly is '$(echo "$aof" | sed -n 2p)', not no"
	mounts=$(docker inspect -f '{{range .Mounts}}{{.Type}}:{{.Destination}} {{end}}' "$REDIS" 2>>"$LOG")
	echo "$mounts" | grep -q 'volume:' && fail preflight "$REDIS has a volume mount ($mounts)"
	tmpfs=$(docker inspect -f '{{json .HostConfig.Tmpfs}}' "$REDIS" 2>>"$LOG")
	echo "$tmpfs" | grep -q '"/data"' || fail preflight "$REDIS has no tmpfs on /data in its configuration ($tmpfs)"
	# 설정만 보지 않고 컨테이너 안에서 /data가 실제로 tmpfs로 붙었는지 본다.
	mnt=$(MSYS_NO_PATHCONV=1 docker exec "$REDIS" sh -c 'grep " /data " /proc/mounts' 2>>"$LOG")
	echo "$mnt" | awk '$2 == "/data" && $3 == "tmpfs" { ok = 1 } END { exit !ok }' || fail preflight "/data inside $REDIS is not a tmpfs mount (${mnt:-no /data line in /proc/mounts})"
	port=$(docker port "$REDIS" 6379/tcp 2>>"$LOG" | tr -d '\r' | paste -sd' ')
	echo "$port" | grep -qw "127.0.0.1:$REDIS_PORT" || fail preflight "$REDIS is not published on 127.0.0.1:$REDIS_PORT ($port)"
	sum "redis: container $REDIS$created image $img id $imgid redis_version $ver | maxmemory-policy=noeviction save='' appendonly=no | /data: $(echo "$mnt" | awk '{ print $3 }') (mount line: $(echo "$mnt" | awk '{ print $1, $2, $3 }')) | docker mounts: ${mounts:-none} | port $port | used by the app: $([ "$METHOD" = redis ] && echo yes || echo 'no (kept up so the three runs share the same VM conditions)')"
	say "redis preflight ok ($REDIS $ver)"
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

# 애플리케이션 시작. $1이 yes면 표본용 진단 설정(HikariPool debug 로그, 정리 작업 주기 1초)으로 띄운다. $2는 이 시작의 로그 파일이다.
# 진단 설정이 아니면 JAVA_TOOL_OPTIONS를 걸지 않는다(터미널에 남은 값도 지운다).
# 초기화와 재구성은 fresh_app이 시작 전에 한다. 이 함수는 DB를 건드리지 않는다.
APP_ARGS="--server.port=$PORT --spring.datasource.url=jdbc:postgresql://localhost:15432/perf --spring.datasource.username=perf --spring.datasource.password=perf --reservation.expiration.enabled=false --reservation.recovery.enabled=false --reservation.hold-creation=$METHOD"
[ "$METHOD" = redis ] && APP_ARGS="$APP_ARGS --spring.data.redis.host=127.0.0.1 --spring.data.redis.port=$REDIS_PORT"
start_app() {
	local diag=$1 code=000
	APPLOG=$2
	for _ in $(seq 1 60); do [ -z "$(listen_pid)" ] && break; sleep 1; done
	[ -z "$(listen_pid)" ] || fail app-start "port $PORT is still in use (pid $(listen_pid))"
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

# 측정 한 번: 처리 중인 요청 확인 -> 시계 조회 -> k6 -> 시계 판정 -> 끝 처리 -> 가운데 구간.
#   쓰기가 있는 실행(hold): 끝 처리는 end_segment다(요청 정리, 애플리케이션 종료, 종료 확인, 최종 S·R·Δ와 불변 조건). 초기화는 fresh_app이 앞에서 했다.
#   천장(get): 쓰지 않는 실행이라 애플리케이션을 띄운 채 요청 정리 뒤 DB 쪽 불변 조건만 본다. 최종 재고 검사는 천장이 끝난 뒤 end_segment가 한다.
# 결과 한 줄을 $RUNDIR/runs.tsv에 남기고 LINE에 담는다. 시계 판정이 ok가 아니면 그 줄을 요약에 적고 전체를 멈춘다(원본은 그대로 둔다).
measure() {
	local run=$1 mode=$2 train=$3 rate=$4 dur=$5
	drain || fail "$run" "requests still in progress after 120s before the run"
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
	END_TXT=""
	if [ "$mode" = get ]; then
		if ! drain; then
			INVALID="$INVALID $run(not drained)"
			fail "$run" "requests still in progress 120s after k6 ended; repetition invalid"
		fi
		db_invariants "$run" "$RUNDIR/$run-invariants.txt"
		grep -q '^violation' "$RUNDIR/$run-invariants.txt" && stop_violation "$run" "$RUNDIR/$run-invariants.txt"
	else
		end_segment "$run" "$train"
	fi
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
	# 500과 503(CSV의 http_req_duration 행만). 5xx 합계와 대조하는 자료다.
	read -r N500 N503 <<<"$(count_status "$RUNDIR/$run.csv")"
	# 최종 S, R, Δ. redis 방식은 종료를 확인한 뒤 읽은 "stock train" 줄에서, DB 방식은 S = sold다(I1이 성립하면 같은 값).
	local stk
	stk=$(grep "^stock train $train:" "$inv")
	if [ -n "$stk" ]; then
		S_FIN=$(echo "$stk" | grep -oE ' S=-?[0-9]+' | cut -d= -f2)
		R_FIN=$(echo "$stk" | grep -oE ' R=-?[0-9]+' | cut -d= -f2)
		D_FIN=$(echo "$stk" | grep -oE 'delta=-?[0-9]+' | cut -d= -f2)
	else
		S_FIN=${SOLD:-}; R_FIN=-; D_FIN=-
	fi
	local rtxt="" ctxt=""
	if [ "$METHOD" = redis ] && [ "$mode" != get ]; then
		rtxt=" | final (after the end check) S=$S_FIN R=$R_FIN delta=$D_FIN $(grep -E '^redis: (seat:valid|exec|released)' "$inv" | sed 's/^redis: //' | paste -sd' ')"
	elif [ "$mode" != get ]; then
		rtxt=" | final (after the end check) S=$S_FIN (= sold under I1)"
	fi
	if [ "$mode" != get ]; then
		ctxt=" | cause events (per execution/hold id, app-$run.log; main = k6 start -> app stop, warmup = app start -> k6 start) $(causes "$APPLOG" "$w0")"
	fi
	if [ "$mode" = get ]; then
		LINE="$run: 200=$R200 non200=$BAD (5xx=$R5XX [500=$N500 503=$N503] timeout=$RTO conn=$RCONN other=$ROTHER) dropped=$RDROP | mid200=$(midrate 200 "$w")/s | 200 p50/p95/p99(ms)=$(pct 200 "$s") | conn first=${FCONN:--} | invariants=$inv_s (app up; db side only) | $valid | $load | $tw | send gap max=${GAP:-n/a} | $TBTXT"
	else
		LINE="$run: 201=$R201 409=$R409 bad=$BAD (5xx=$R5XX [500=$N500 503=$N503] timeout=$RTO conn=$RCONN other=$ROTHER) dropped=$RDROP | mid 201=$(midrate 201 "$w")/s 409=$(midrate 409 "$w")/s | 201 p50/p95/p99(ms)=$(pct 201 "$s") | 409 p50/p95/p99(ms)=$(pct 409 "$s") | sellout k6=${SELL:-not reached} server(reference only)=${SRVSELL:--} | conn first=${FCONN:--}$HIKARI | train$train holds=$HOLDS sold=$SOLD$rtxt | invariants=$inv_s | $valid | $load | $tw | send gap max=${GAP:-n/a} | $END_TXT$ctxt | $TBTXT"
	fi
	# 열 15~19: 500, 503, 최종 S, R, Δ(DB 방식의 R과 Δ는 -)
	printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$run" "$R201" "$R409" "$BAD" "$RDROP" \
		"$(midrate 201 "$w")" "$(midrate 409 "$w")" "${SELL:-}" "$(pct 201 "$s")" "$(pct 409 "$s")" "$SOLD" "$VIOL" "$valid" "${FCONN:-}" \
		"$N500" "$N503" "${S_FIN:-}" "$R_FIN" "$D_FIN" >>"$RUNDIR/runs.tsv"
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
say "run-all start ($KIND, $METHOD): results in $RUNDIR"
# 결과 폴더, 커밋, 작업 트리를 표준 출력에도 찍는다. 반복마다 작업 트리의 소스로 다시 빌드해 띄우므로 본 측정은 깨끗한 트리에서만 한다.
COMMIT=$(git rev-parse --short HEAD 2>/dev/null)
CHANGED=$(git status --porcelain 2>/dev/null)
if [ -z "$CHANGED" ]; then TREE="clean"; else TREE="CHANGED ($(echo "$CHANGED" | wc -l) entries: $(echo "$CHANGED" | awk '{ print $NF }' | paste -sd' '))"; fi
say "commit ${COMMIT:-unknown}, working tree $TREE"
# k6를 가장 먼저 확인한다. 없거나 버전이 다르면 Docker와 측정용 DB를 건드리기 전에 멈춘다.
K6_EXE=$(command -v k6 2>/dev/null)
K6_VER_OUT=""
[ -n "$K6_EXE" ] && K6_VER_OUT=$("$K6_EXE" version 2>&1 | head -1)
sum "experiment 7 run-all  kind=$KIND  method=$METHOD  started=$(date '+%Y-%m-%d %H:%M:%S')  commit=${COMMIT:-unknown}  working tree=$TREE"
if [ -n "$CHANGED" ]; then
	[ "$KIND" = full ] && fail preflight "the working tree is not clean ($TREE); the measurement runs only on a clean tree"
	say "WARNING: the working tree is not clean; allowed only because kind=$KIND"
	sum "WARNING: working tree not clean (allowed for kind=$KIND only; the measurement refuses it)"
fi
case "$KIND" in
	full) sum "kind full: the measurement (values fixed in the script)" ;;
	short) sum "kind short: short trial to check control flow and outputs (values fixed in the script); numbers are not results" ;;
	rig-check) sum "kind rig-check: rig acceptance check, GET /trains/4 at 1000/s once for $DUR with $VUS VUs, clock checks on; pass = dropped 0, non-200 0, mid200 >= 950/s, clock check ok" ;;
esac
sum "k6: windows direct, ${K6_EXE:-not found}, version: ${K6_VER_OUT:-n/a} (required $K6_VERSION), target http://127.0.0.1:$PORT"
sum "trains: all 1,000 seats (1 target/uncontended, 3 warmup, 4 ceiling GET, 5 sold out from the start); no success-path limit run (ADR 0009)"
sum "changed from 8-2: k6 runs on Windows directly (8-2: k6 in Docker), so both methods are measured again on this rig and 8-2 absolute numbers are reference only; all trains 1,000 seats, so the warmup on train 3 mixes rejections (409) after about 1,000 successes; sold-out run added; clock checks added; HikariCP debug log and housekeeping ${HIKARI_PERIOD_MS}ms only in the sample section (the app is restarted for it), not in the result runs"
sum "changed from experiment 6 (ADR 0010): the app is stopped and started again before every run that writes (uncontended, target x3, sold out, sample), each start followed by its own warmup; the ceiling steps follow one start and are not reset between steps (GET only); at the end of each segment the script drains, stops the app, confirms the process, DB sessions and Redis connections ended (perf/redis-rebuild.sh check), then reads the final state; perf-redis is up in every method; numbers are compared only among the three experiment-7 runs"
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
redis_preflight

# 시계 컨테이너: 주 프로세스가 1초 간격 기록을 내보내고, 같은 컨테이너에 조회 채널을 연다.
MSYS_NO_PATHCONV=1 docker run -d --name "$CLOCK" --tmpfs /var/lib/postgresql --entrypoint sh "$CLOCK_IMAGE" -c "$CLOCK_LOOP" >>"$LOG" 2>&1 || fail preflight "docker run $CLOCK failed"
CLOCK_STARTED=yes
sum "clock container $CLOCK: image $CLOCK_IMAGE, volume mounts: $(docker inspect -f '{{range .Mounts}}{{.Type}}:{{.Name}} {{end}}' "$CLOCK" 2>/dev/null | sed 's/ *$//;s/^$/none/')"
{ docker logs -f "$CLOCK" 2>>"$LOG" | while read -r g u; do echo "$EPOCHREALTIME $g $u"; done >>"$CLOCK_MON"; } &
CLOCK_MON_PID=$!
coproc CQ { MSYS_NO_PATHCONV=1 docker exec -i "$CLOCK" sh -c "$CLOCK_SERVE" 2>>"$LOG"; }
# 채널을 연 뒤 첫 조회는 연결을 맺느라 늦다(9-2a에서 약 0.26초). 판정에 넣지 않고 기록만 한다.
clock_query channel-open || fail preflight "the clock channel to $CLOCK did not answer"
read -r _ VM_CAL VM_UP _ <<<"$Q"
# 부팅 시각(Docker 쪽 달력 시각 - uptime)은 세 결과 폴더가 같은 가상 머신 구간에서 나왔는지 대조하는 값이다.
sum "docker vm uptime at the first clock query: ${VM_UP}s ($(awk -v u="$VM_UP" 'BEGIN { printf "%.1f h", u / 3600 }')), vm boot time (docker calendar - uptime): $(date -d "@$(awk -v c="$VM_CAL" -v u="$VM_UP" 'BEGIN { printf "%d", c - u }')" '+%Y-%m-%d %H:%M:%S %z')"
clock_preflight
case $? in
	0) say "clock preflight passed" ;;
	1) fail preflight "INVALID_TIMEBASE in the windows clock preflight (the measurement was not started)" ;;
	*) fail preflight "TIMEBASE_UNKNOWN in the windows clock preflight (the measurement was not started)" ;;
esac
say "preflight ok"

# ---------------------------------------------------------------- 애플리케이션과 예열
sum ""
sum "== 0. start and warmup (warmups are not recorded as results; every start below has its own warmup line)"
fresh_app ceiling warmup no
sum "app: java=${JAVA_VER:-unknown} hikari diagnostics=off (no HikariPool debug, no JAVA_TOOL_OPTIONS) except the sample section"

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
# 천장 구간의 끝: 애플리케이션을 내리고 종료를 확인한 뒤, 예열(열차 3)이 남긴 상태로 최종 검사를 한다.
end_segment ceiling-end 3
sum "ceiling segment end: $END_TXT | final state (after the end check): $(grep -E '^(stock train|redis: (seat:valid|exec|released))' "$RUNDIR/ceiling-end-invariants.txt" | sed 's/^redis: //' | paste -sd' ' | sed 's/^$/invariants ok (db side)/')"

# ---------------------------------------------------------------- 2. 몰리지 않을 때
sum ""
sum "== 2. uncontended (train 1, 100/s, $DUR)"
fresh_app calm calm-warmup no
measure calm hold 1 100 "$DUR"
sum "$LINE"
say "uncontended done"

# ---------------------------------------------------------------- 3. 목표 장면 3번
# 넘칠 수 있는 실행(목표 장면, 처음부터 매진, 표본용 실행)은 버려진 반복이 나와도 기록하고 다음 실행으로 넘어간다.
sum ""
sum "note: in the runs that can overload (sections 3-5) dropped iterations are recorded and the script moves on. Their numbers are observations under the ${VUS}-VU limit."
sum "== 3. target scene (train 1, 1000/s, $DUR) x3"
for i in 1 2 3; do
	fresh_app "target-$i" "target-$i-warmup" no
	measure "target-$i" hold 1 1000 "$DUR"
	sum "$LINE"
	say "target-$i done (201=$R201 409=$R409 bad=$BAD [500=$N500 503=$N503] dropped=$RDROP S=$S_FIN R=$R_FIN delta=$D_FIN)"
done
T=$RUNDIR/runs.tsv
col() { grep '^target-' "$T" | cut -f"$1"; }
colp() { grep '^target-' "$T" | cut -f"$1" | cut -d/ -f"$2"; }
# 매진 시간: 1,000번째 201에 이르지 못한 반복은 "not reached"로 두고, 이른 반복만 모아 전체의 매진 시간처럼 요약하지 않는다.
reached=$(col 8 | grep -c '[0-9]')
if [ "$reached" = 3 ]; then
	sellsum=$(stat3 $(col 8 | tr -d s))
else
	sellsum="not reached in $((3 - reached)) of 3 runs ($(grep '^target-' "$T" | awk -F'\t' '$8 == "" { printf "%s%s", (n++ ? " " : ""), $1 }')); no summary over the reached runs only"
fi
sum "median (min-max) of 3:"
sum "  mid 201/s=$(stat3 $(col 6))  mid 409/s=$(stat3 $(col 7))  sellout(s)=$sellsum"
sum "  201 p50=$(stat3 $(colp 9 1)) p95=$(stat3 $(colp 9 2)) p99=$(stat3 $(colp 9 3)) (ms)"
sum "  409 p50=$(stat3 $(colp 10 1)) p95=$(stat3 $(colp 10 2)) p99=$(stat3 $(colp 10 3)) (ms)"
sum "  non-201/409=$(stat3 $(col 4))  dropped=$(stat3 $(col 5))  conn first(s)=$(stat3 $(col 14 | tr -d s))"
sum "  500 per run: $(col 15 | paste -sd/)  503 per run: $(col 16 | paste -sd/)  final S: $(col 17 | paste -sd/)  R: $(col 18 | paste -sd/)  delta: $(col 19 | paste -sd/)"
# 기준 1을 넷으로 나눠 적는다(로드맵 10-2): 최종 재고·점유 범위 검사, DB 판매 목표 S = 1000, 201 응답 목표 1,000건, 종합.
# 범위 검사는 DB 방식이 I1, redis 방식이 0 <= S <= T, 0 <= R <= T - S다(위반이면 위에서 이미 멈췄다). 판매량은 S로 본다(DB 방식의 sold는 I1 아래에서 S와 같다).
c1r=$(grep '^target-' "$T" | awk -F'\t' '$12 == 0 { n++ } END { print (n == 3) ? "pass" : "fail" }')
c1s=$(grep '^target-' "$T" | awk -F'\t' '$17 == 1000 { n++ } END { print (n == 3) ? "pass" : "fail" }')
c1c=$(grep '^target-' "$T" | awk -F'\t' '$2 == 1000 { n++ } END { print (n == 3) ? "pass" : "fail" }')
c1v=fail; [ "$c1r" = pass ] && [ "$c1s" = pass ] && [ "$c1c" = pass ] && c1v=pass
c2v=$(grep '^target-' "$T" | awk -F'\t' '$4 == 0 && $5 == 0 { n++ } END { print (n == 3) ? "pass" : "fail" }')
c3v=$(grep '^target-' "$T" | awk -F'\t' '{ split($9, a, "/"); split($10, b, "/"); if (a[3] != "" && a[3] + 0 <= 1000 && b[3] != "" && b[3] + 0 <= 1000) n++ } END { print (n == 3) ? "pass" : "fail" }')
sum "criterion 1 split (all 3 runs): final stock/holding range check=$c1r  DB sales target S=1000=$c1s (S: $(col 17 | paste -sd/))  201 target 1,000=$c1c (201: $(col 2 | paste -sd/))  criterion 1 overall=$c1v"
grep '^target-' "$T" | awk -F'\t' '$19 ~ /^[0-9]+$/ && $19 > 0 && $17 < 1000 { printf "  %s: no stock range violation in the final state, but the sales target was not met (S=%s delta=%s); this inequality alone does not show that no double release happened during the run\n", $1, $17, $19 }' >>"$SUM"
sum "criteria (all 3 runs): 1 overall=$c1v  2 zero non-201/409 and dropped=$c2v  3 p99<=1s for 201 and 409=$c3v"

# ---------------------------------------------------------------- 4. 처음부터 매진
# 잔여 0인 열차 5에 거절 경로만 보낸다. 201은 0건이어야 한다(어긋나면 그대로 적는다).
sum ""
sum "== 4. sold out from the start (train 5: 0 available, 1,000 ACTIVE holds; 1000/s, $DUR; values observed under the ${VUS}-VU limit)"
fresh_app soldout soldout-warmup no
measure soldout hold 5 1000 "$DUR"
sum "$LINE"
so=""
[ "${R201:-0}" != 0 ] && so="$so NOT OK (201=$R201)"
{ [ "${HOLDS:-}" != 1000 ] || [ "${SOLD:-}" != 1000 ]; } && so="$so NOT OK (train5 holds=${HOLDS:-?} sold=${SOLD:-?}, expected 1000/1000)"
[ "$METHOD" = redis ] && [ "${R_FIN:-}" != 0 ] && so="$so NOT OK (train5 R=${R_FIN:-?}, expected 0)"
sum "sold-out check (201=0, train5 holds=1000 sold=1000$([ "$METHOD" = redis ] && echo ' R=0')):${so:- ok}"
say "sold-out done (201=$R201 409=$R409 bad=$BAD [500=$N500 503=$N503] dropped=$RDROP)"

# ---------------------------------------------------------------- 5. 표본용 실행 (진단)
# HikariCP 진단 설정으로 다시 띄운다. 종료 확인, 초기화, 재구성, 시작 뒤 확인, 예열은 다른 반복과 같은 절차다.
# 풀 대기 값과 Connection not added 줄 수는 이 실행의 진단값이다. 앞선 실행의 값이 아니다.
sum ""
sum "== 5. sample run (diagnostic): app restarted with HikariPool debug log and housekeeping ${HIKARI_PERIOD_MS}ms (JAVA_TOOL_OPTIONS on that gradlew command only)"
fresh_app sample sample-warmup yes
sum "sample app: java=${JAVA_VER:-unknown}; log $APPLOG"
# 정리 작업 주기가 실제로 적용됐는지: 이 시작의 예열이 끝날 때까지 app-sample.log에 남은 Pool stats 줄의 간격(중앙값)
HK=$(hikari_lines | gawk '$2 == "stats" { if (n > 0) d[n] = $1 - p; p = $1; n++ } END { if (n < 2) { print "n/a"; exit } m = asort(d); printf "%.2f %d", d[int((m + 1) / 2)], n }')
if [ "$HK" = n/a ]; then
	sum "hikari pool stats: fewer than 2 lines in $APPLOG -> pool wait NOT observed in this run"
else
	set -- $HK
	applied=no; awk -v m="$1" -v p="$HIKARI_PERIOD_MS" 'BEGIN { exit !(m <= p / 1000 * 1.5) }' && applied=yes
	sum "hikari pool stats: median interval ${1}s over $2 lines until the warmup end of this start (requested ${HIKARI_PERIOD_MS}ms) -> period applied=$applied"
fi
sum "sample run (train 1, 1000/s, $DUR; pg_stat_activity per connection and :$PORT connections every second; the pg_stat_activity sampler calls docker exec every second during this run; numbers of this run are diagnostics, not results)"
measure sample hold 1 1000 "$DUR"
sum "$LINE"
# 연결별 표본이 실제로 찍혔는지(연결 이름 train-reservation으로 고른다). 0행이면 표본의 집계는 비어 있다.
sum "sample-pg.txt rows (connections named $JDBC_APP, one row per connection per second): $(wc -l <"$RUNDIR/sample-pg.txt" 2>/dev/null || echo 'file missing')"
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
