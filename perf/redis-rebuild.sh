#!/usr/bin/env bash
# ADR 0010 재구성 절차(R5)의 B~F'를 하는 스크립트다. 측정의 반복마다 하는 초기화(perf/run-all.sh)와 복구가 함께 쓴다.
# 사용(Git Bash, 저장소 루트):
#   bash perf/redis-rebuild.sh check   [--app-pid <pid>]   A, B, C만 한다. 초기화·재구성 SQL이나 Redis 변경 명령은 실행하지 않는다.
#                                                          남은 DB 세션은 종료할 수 있으며, 진행 중인 트랜잭션의 결과에 영향을 줄 수 있다.
#   bash perf/redis-rebuild.sh rebuild [--app-pid <pid>]   A, B, C를 확인한 뒤 D, E, F, F'를 한다.
#   --app-pid: 내린 애플리케이션의 Windows PID. 주면 그 PID가 끝났는지도 본다(perf/run-all.sh가 준다).
# 대상은 고정이다: 측정용 DB perf-pg(DB perf, 사용자 perf), 측정용 Redis perf-redis, 연결 이름 train-reservation, 포트 18080.
# B는 연결 이름 train-reservation의 세션에 상태와 관계없이 종료 신호를 보낸다. 신호를 받은 세션마다 PID, state, xact_start,
#   query의 앞부분을 "rebuild: B terminate: ..." 줄로 남기고, 건수를 "rebuild: B terminated: requested=N with-xact=X remaining=R"
#   한 줄로 남긴다(perf/run-all.sh가 이 줄을 읽는다). 목록 읽기와 종료를 한 문장으로 해서, 기록한 상태와 신호를 받은 세션이 같다.
# 단계마다 "rebuild: <단계> ..." 한 줄을 찍는다. 끝까지 가면 마지막 줄이 "rebuild: done ..."이고 0으로 끝난다.
# 멈추면 마지막 줄이 "rebuild: refused at <단계>: <이유>"이고 1로 끝난다. 멈춘 뒤에는 seat:valid를 넣지 않는다.
#
# 전제(ADR 0010 그대로): "재고를 변경하는 애플리케이션은 하나다. 재구성 전에 애플리케이션과 모든 작업을 중단하고,
#   기존 DB 세션과 Redis 연결에서 뒤늦은 변경이 발생할 수 없음을 확인한다. 재구성 완료 전에는 재시작하지 않는다."
# 첫 실행과 단독 실행의 보호: B에서 연결 이름 train-reservation의 세션을 끝낸 뒤, 이 스크립트 자신을 뺀 클라이언트 세션이
#   하나라도 남으면 이름과 관계없이 거절한다. 이름이 틀려 0행인 것을 종료로 오인하지 않기 위해서다(측정용 DB는 전용이다).
# 명령줄 도구의 오류를 성공이나 빈 결과로 읽지 않는다. psql은 ON_ERROR_STOP으로 SQL 오류에서 실패하고, redis-cli는 -e로
#   오류 응답에서 실패한다. 결과는 정해진 모양인지 확인한 뒤에 쓴다. 키 목록은 SCAN 대신 스크립트 안의 KEYS로 한 번에 읽는다.
# 측정용 컨테이너와 볼륨은 만들거나 지우지 않는다. 컨테이너가 없으면 거절한다.
# 본문 전체를 함수로 감싼다. 도는 중에 파일이 바뀌어도 그 실행이 깨지지 않게 한다(perf/run-all.sh와 같은 이유).
main() {
set -u

DB=perf-pg
REDIS=perf-redis
JDBC_APP='train-reservation'
PORT=18080
# 애플리케이션의 main 클래스 이름. A에서 이 이름이 명령줄에 든 java.exe가 없는지 본다.
APP_MAIN='TrainReservationSpringApplication'
# B: 남은 세션에 종료 신호를 보낸 뒤 사라지기를 기다리는 최대 초
B_WAIT=30
# A: 다시 나타나지 않는지 보는 관측 횟수와 간격(초)
A_OBS=3
A_GAP=1

MODE=${1:-}
shift || true
APP_PID=""
while [ $# -gt 0 ]; do
	case "$1" in
		--app-pid) APP_PID=${2:-}; shift 2 || true ;;
		*) echo "usage: bash perf/redis-rebuild.sh <check|rebuild> [--app-pid <pid>]" >&2; exit 2 ;;
	esac
done
case "$MODE" in check | rebuild) ;; *) echo "usage: bash perf/redis-rebuild.sh <check|rebuild> [--app-pid <pid>]" >&2; exit 2 ;; esac
case "$APP_PID" in "" | *[!0-9]*) [ -n "$APP_PID" ] && { echo "usage: --app-pid takes a number" >&2; exit 2; } ;; esac

cd "$(dirname "$0")/.." || exit 1

say() { echo "rebuild: $*"; }
refuse() { echo "rebuild: refused at $1: $2"; exit 1; }

# psql 한 문장. SQL 오류, 연결 오류, docker 오류는 0이 아닌 값으로 돌아온다. 표준 출력만 돌려준다.
pq() { MSYS_NO_PATHCONV=1 docker exec "$DB" psql -X -U perf -d perf -At -F ' ' -v ON_ERROR_STOP=1 -c "$1"; }
# redis-cli 한 명령. 오류 응답도 0이 아닌 값으로 돌아온다(-e).
rc() { MSYS_NO_PATHCONV=1 docker exec "$REDIS" redis-cli -e "$@"; }
isint() { [[ "$1" =~ ^-?[0-9]+$ ]]; }

# ------------------------------------------------------------ 시작 전: 컨테이너가 떠 있는지
[ "$(docker inspect -f '{{.State.Running}}' "$DB" 2>/dev/null)" = true ] || refuse preflight "$DB is not running"
[ "$(docker inspect -f '{{.State.Running}}' "$REDIS" 2>/dev/null)" = true ] || refuse preflight "$REDIS is not running"

# ------------------------------------------------------------ A. 애플리케이션이 끝났는지
# 포트가 빈 것만 보지 않는다. (1) 18080을 듣는 프로세스가 없다 (2) 받은 PID가 끝났다 (3) main 클래스 이름이 명령줄에 든 java.exe가 없다.
# 자동 재시작 장치는 이 측정 구성에 없다. 다시 나타나지 않는지 A_GAP초 간격으로 A_OBS번 관측한다.
# (3)은 PowerShell로 프로세스 목록을 읽는다. 읽기가 실패하면 0개로 읽지 않고 거절한다.
a_once() {
	local lp out
	lp=$(netstat -ano 2>/dev/null | awk -v p=":$PORT" '$2 ~ p"$" && $4 == "LISTENING" { print $5; exit }')
	[ -z "$lp" ] || refuse A "port $PORT is listening (pid $lp)"
	if [ -n "$APP_PID" ]; then
		tasklist //FI "PID eq $APP_PID" //NH 2>/dev/null | grep -qw "$APP_PID" && refuse A "the application pid $APP_PID is still running"
	fi
	out=$(powershell.exe -NoProfile -NonInteractive -Command "\$n = @(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" -ErrorAction Stop | Where-Object { \$_.CommandLine -like '*$APP_MAIN*' }).Count; 'count=' + \$n" 2>/dev/null | tr -d '\r')
	[[ "$out" =~ ^count=[0-9]+$ ]] || refuse A "could not read the java process list (output: ${out:-none})"
	[ "$out" = count=0 ] || refuse A "a java process with $APP_MAIN on its command line is running (${out#count=})"
}
for i in $(seq 1 "$A_OBS"); do
	[ "$i" -gt 1 ] && sleep "$A_GAP"
	a_once
done
say "A ok: port $PORT free, ${APP_PID:+pid $APP_PID ended, }no java process with $APP_MAIN, ${A_OBS} observations ${A_GAP}s apart"

# ------------------------------------------------------------ B. PostgreSQL의 세션
# 목록 읽기와 종료 신호를 한 문장으로 한다. 따로 읽으면 기록한 상태와 신호를 받은 세션이 어긋날 수 있다.
# 한 행 = pid|state|xact_start|신호 결과(true/false)|query 앞 80자(공백을 하나로, '|'는 '/'로). 모양을 검사한 뒤에 쓴다.
tl=$(pq "select pid || '|' || coalesce(state, '-') || '|' || coalesce(xact_start::text, '-') || '|' || pg_terminate_backend(pid)::text || '|' || left(translate(regexp_replace(coalesce(query, ''), '\s+', ' ', 'g'), '|', '/'), 80) from pg_stat_activity where application_name = '$JDBC_APP' order by pid") || refuse B "psql failed (list and terminate $JDBC_APP sessions)"
tl=$(echo "$tl" | tr -d '\r' | sed '/^$/d')
treq=0; txact=0; tnosig=0
if [ -n "$tl" ]; then
	echo "$tl" | grep -qvE '^[0-9]+\|[^|]+\|[^|]+\|(true|false)\|' && refuse B "unexpected psql output (list and terminate): $(echo "$tl" | grep -vE '^[0-9]+\|[^|]+\|[^|]+\|(true|false)\|' | head -1)"
	while IFS='|' read -r tpid tstate txs tsig tq; do
		treq=$((treq + 1))
		[ "$txs" != - ] && txact=$((txact + 1))
		[ "$tsig" = true ] || tnosig=$((tnosig + 1))
		say "B terminate: pid=$tpid state=$tstate xact_start=$txs signal=$tsig query=$tq"
	done <<<"$tl"
fi
n=0
if [ "$treq" -gt 0 ]; then
	# 종료 신호를 보낸 것은 세션이 사라졌다는 뜻이 아니다. 0행이 될 때까지 다시 본다.
	for _ in $(seq 1 "$B_WAIT"); do
		sleep 1
		n=$(pq "select count(*) from pg_stat_activity where application_name = '$JDBC_APP'") || refuse B "psql failed (count $JDBC_APP sessions)"
		isint "$n" || refuse B "unexpected psql output: $n"
		[ "$n" = 0 ] && break
	done
fi
say "B terminated: requested=$treq with-xact=$txact remaining=$n (signal not sent: $tnosig)"
[ "$n" = 0 ] || refuse B "$n session(s) named $JDBC_APP still present ${B_WAIT}s after pg_terminate_backend"
# 이름과 관계없이, 이 psql 자신을 뺀 클라이언트 세션이 남으면 거절한다(첫 실행과 단독 실행의 보호).
others=$(pq "select pid || ' ' || coalesce(nullif(application_name, ''), '-') || ' ' || coalesce(usename, '-') || ' ' || coalesce(state, '-') from pg_stat_activity where backend_type = 'client backend' and pid <> pg_backend_pid() order by pid") || refuse B "psql failed (list client sessions)"
[ -z "$others" ] || refuse B "unidentified client session(s) remain on $DB (pid name user state): $(echo "$others" | paste -sd';')"
p=$(pq "select count(*) from pg_prepared_xacts") || refuse B "psql failed (pg_prepared_xacts)"
isint "$p" || refuse B "unexpected psql output: $p"
[ "$p" = 0 ] || refuse B "pg_prepared_xacts has $p row(s)"
say "B ok: no session named $JDBC_APP, no other client session, pg_prepared_xacts 0"

# ------------------------------------------------------------ C. Redis의 연결
# CLIENT LIST가 성공하고, 모든 줄이 id=로 시작하고, 줄이 하나이며 그것이 이 명령 자신(cmd=client|list)이어야 한다.
cl=$(rc CLIENT LIST) || refuse C "redis-cli CLIENT LIST failed"
cl=$(echo "$cl" | tr -d '\r' | sed '/^$/d')
[ -n "$cl" ] || refuse C "CLIENT LIST returned nothing"
echo "$cl" | grep -qv '^id=' && refuse C "unexpected CLIENT LIST output: $(echo "$cl" | head -1)"
cn=$(echo "$cl" | wc -l)
if [ "$cn" != 1 ] || ! echo "$cl" | grep -q 'cmd=client|list'; then
	refuse C "connection(s) other than this tool remain on $REDIS ($cn line(s) in CLIENT LIST): $(echo "$cl" | grep -v 'cmd=client|list' | grep -oE '(addr|name|cmd)=[^ ]*' | paste -sd' ')"
fi
say "C ok: CLIENT LIST shows only this tool's connection"

if [ "$MODE" = check ]; then
	say "done (check only: no reset/rebuild SQL and no Redis write command were run; remaining DB sessions may have been terminated, which can affect in-flight transactions)"
	exit 0
fi

# ------------------------------------------------------------ D. 열차마다 T와 S를 한 문장으로
D_SQL="select t.id, t.total_seats, coalesce(sum(h.seats) filter (where h.status in ('ACTIVE', 'PAYING', 'CONFIRMED')), 0) from train t left join hold h on h.train_id = t.id group by t.id, t.total_seats order by t.id"
d1=$(pq "$D_SQL") || refuse D "psql failed (T and S per train)"
[ -n "$d1" ] || refuse D "no trains in $DB"
expect=""
while read -r id t s; do
	isint "$id" && isint "$t" && isint "$s" || refuse D "unexpected row: $id $t $s"
	if [ "$s" -lt 0 ] || [ "$s" -gt "$t" ]; then refuse D "train $id has S=$s outside 0..T=$t (oversold); stop and report"; fi
	expect="$expect$id $((t - s))"$'\n'
done <<<"$d1"
say "D ok: $(echo "$d1" | awk '{ printf "%strain %s T=%s S=%s", (NR > 1 ? ", " : ""), $1, $2, $3 }')"

# ------------------------------------------------------------ E. 지우고 넣기(컨테이너 안에서 한 번에)
# 한 스크립트 안에서 seat:valid를 먼저 지우고, 기록과 재고 키를 지운 뒤, 열차마다 seat:stock:{id} = T - S를 넣는다.
# 스크립트 안의 명령 오류는 스크립트 오류가 되어 redis-cli가 0이 아닌 값으로 끝난다. 중간에 끊기면 처음부터 다시 한다.
E_LUA="redis.call('DEL', 'seat:valid')
local deleted = 0
for _, pattern in ipairs({'seat:exec:*', 'seat:released:*', 'seat:stock:*'}) do
	local keys = redis.call('KEYS', pattern)
	for i = 1, #keys, 1000 do
		redis.call('DEL', unpack(keys, i, math.min(i + 999, #keys)))
	end
	deleted = deleted + #keys
end
for i = 1, #ARGV, 2 do
	redis.call('SET', 'seat:stock:' .. ARGV[i], ARGV[i + 1])
end
return deleted"
# shellcheck disable=SC2086
del=$(rc EVAL "$E_LUA" 0 $(echo "$expect" | sed '/^$/d' | tr '\n' ' ')) || refuse E "redis EVAL failed (seat:valid may already be deleted; run again from the start)"
del=$(echo "$del" | tr -d '\r')
isint "$del" || refuse E "unexpected EVAL output: $del"
say "E ok: seat:valid deleted, $del record/stock key(s) deleted, $(echo "$expect" | sed '/^$/d' | wc -l) stock key(s) set"

# ------------------------------------------------------------ F. 검증
# (1) D의 문장을 다시 실행해 열차 ID, T, S 전체가 같다.
d2=$(pq "$D_SQL") || refuse F "psql failed (T and S per train, second read)"
[ "$d1" = "$d2" ] || refuse F "T or S changed between D and F (D: $(echo "$d1" | paste -sd';') F: $(echo "$d2" | paste -sd';')); not overwriting, find the cause"
# (2) Redis의 키 전체가 재고 키 집합과 같고 값이 T - S다. 빠지거나 남는 키, 실행 기록, 반환 표시, seat:valid가 없다.
F_LUA="local out = {}
for _, k in ipairs(redis.call('KEYS', '*')) do
	local t = redis.call('TYPE', k)['ok']
	if t == 'string' then out[#out + 1] = k .. ' ' .. redis.call('GET', k) else out[#out + 1] = k .. ' <' .. t .. '>' end
end
return out"
got=$(rc EVAL "$F_LUA" 0) || refuse F "redis EVAL failed (read all keys)"
got=$(echo "$got" | tr -d '\r' | sed '/^$/d' | sort)
want=$(echo "$expect" | sed '/^$/d' | awk '{ print "seat:stock:" $1 " " $2 }' | sort)
if [ "$got" != "$want" ]; then
	refuse F "redis keys differ from the expected stock keys (missing: $(comm -13 <(echo "$got") <(echo "$want") | paste -sd';') extra: $(comm -23 <(echo "$got") <(echo "$want") | paste -sd';'))"
fi
sz=$(rc DBSIZE) || refuse F "redis DBSIZE failed"
sz=$(echo "$sz" | tr -d '\r')
[ "$sz" = "$(echo "$want" | wc -l)" ] || refuse F "DBSIZE $sz differs from $(echo "$want" | wc -l) stock keys"
say "F ok: T and S unchanged, keys = stock keys only ($sz), values = T - S, no seat:exec, seat:released or seat:valid"

# ------------------------------------------------------------ F'. 모두 통과했을 때만 seat:valid = 1
v=$(rc SET seat:valid 1) || refuse "F'" "redis SET seat:valid failed"
v=$(rc GET seat:valid) || refuse "F'" "redis GET seat:valid failed"
v=$(echo "$v" | tr -d '\r')
[ "$v" = 1 ] || refuse "F'" "GET seat:valid returned '$v'"
say "F' ok: seat:valid = 1"
say "done: $(echo "$want" | awk '{ sub("seat:stock:", "", $1); printf "%strain %s R=%s", (NR > 1 ? ", " : ""), $1, $2 }')"
}
main "$@"
