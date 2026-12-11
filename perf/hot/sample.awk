# 실험 12 5.1 표본용 실행: 초마다 대기 이벤트별 연결 수, pg_blocking_pids가 비지 않은 연결 수, HikariCP 풀 대기 수.
# 진단용이고 판정에 쓰지 않는다. 표본은 1초 간격이라 짧은 대기를 놓칠 수 있다(표본에 없다고 대기가 없었다고 쓰지 않는다).
# 사용: gawk -v A=<본 실행 시작 epoch> -v B=<본 실행 끝 epoch> -f perf/hot/sample.awk sample-pg.txt hikari.txt
#   sample-pg.txt: 연결마다 한 줄 "시각|pid|pg_blocking_pids|state|대기 이벤트 형식|대기 이벤트|xact_start|state_change|쿼리 앞 80자"(1차 sampler_pg와 같은 꼴)
#   hikari.txt: 줄마다 "epoch 종류 waiting"(1차 hikari_lines와 같은 꼴, 종류는 stats 또는 notadded)
# 출력: 초마다 한 줄(본 실행 시작부터의 초) "t=<초> conns=<연결 수> blocked=<수> hikari_waiting_max=<값|none> <state 형식/이벤트>=<수> ..."
#   끝에 전체 합계 한 줄(SAMPLE ...)
function sec(t) { return int(t - A) }
ARGIND == 1 {
	split($0, f, "|")
	if (f[1] + 0 < A || f[1] + 0 > B) next
	s = sec(f[1]); seen[s] = 1
	key = f[4] " " f[5] "/" f[6]
	if (!((s, key) in cnt)) keys[s] = keys[s] SUBSEP key
	cnt[s, key]++; conns[s]++; rows++
	tot[key]++
	if (f[3] != "{}") { blk[s]++; nblk++ }
	next
}
ARGIND == 2 {
	if ($1 + 0 < A || $1 + 0 > B) next
	s = sec($1); seen[s] = 1
	if ($2 == "stats") { if (!(s in hw) || $3 + 0 > hw[s]) hw[s] = $3 + 0; nstats++; if ($3 + 0 > hmax) hmax = $3 + 0 }
	if ($2 == "notadded") na++
	next
}
END {
	n = asorti(seen, ss, "@ind_num_asc")
	for (i = 1; i <= n; i++) {
		s = ss[i]
		line = sprintf("t=%d conns=%d blocked=%d hikari_waiting_max=%s", s, conns[s] + 0, blk[s] + 0, (s in hw) ? hw[s] : "none")
		m = split(substr(keys[s], 2), kk, SUBSEP)
		for (j = 1; j <= m; j++) line = line " " kk[j] "=" cnt[s, kk[j]]
		print line
	}
	agg = ""
	for (key in tot) agg = agg sprintf(" [%s]=%d", key, tot[key])
	printf "SAMPLE seconds=%d pg_rows=%d blocked_rows=%d hikari_stats_lines=%d hikari_waiting_max=%s connection_not_added_lines=%d totals:%s\n", n, rows + 0, nblk + 0, nstats + 0, nstats ? hmax : "none", na + 0, agg
}
