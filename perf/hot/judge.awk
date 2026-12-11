# 실험 12의 L 선정(3.3), 재현 판정(5.2), 대조 해석(5.3). run.sh가 묶음이 끝난 뒤 runs.tsv로 부른다.
# 사용: gawk -F'\t' -v MODE=<explore|repro|control> [-v L=<단계>] [-v BASE_P99=… -v REPRODUCED=delay,fail,drop] -f perf/hot/judge.awk runs.tsv
# runs.tsv의 첫 줄은 열 이름이다. outcome이 ok인 줄만 쓴다(조건 미달로 다시 돈 실행은 ok인 쪽이 원래 자리를 대신한다).
# 세 현상(일반 집단):
#   delay: 측정 창 p99 > 2 × 기준 p99   fail: 201이 아닌 결과 > 0   drop: 버려진 반복(dropped_iterations) > 0
# 마지막 줄은 기계용 한 줄(JUDGE ...)이다. 묶음의 꼴이 맞지 않으면 "JUDGE error=..."를 내고 종료 코드 3으로 끝난다.
function num(x) { return x != "none" && x != "" }
function fail_out(msg) { print "JUDGE error=" msg; err = 1; exit 3 }
function fmt(x) { return num(x) ? sprintf("%.3f", x) : "none" }
NR == 1 { for (i = 1; i <= NF; i++) c[$i] = i; next }
$c["outcome"] == "ok" {
	k++
	stage[k] = $c["stage"]; label[k] = $c["label"]
	p99[k] = $c["win_p99"]; non201[k] = $c["gen_non201"] + 0; drop[k] = $c["gen_dropped"] + 0
	winn[k] = $c["win_n"]
}
END {
	if (err) exit 3
	if (MODE == "explore") explore()
	else if (MODE == "repro") repro()
	else if (MODE == "control") control()
	else fail_out("unknown-mode")
}

# 3.3: 탐색 [0,125,250,500,1000,0]. 기준 = 1번째와 6번째 실행의 p99 가운데 큰 값.
function explore(   i, b, bu, why, L, s) {
	if (k != 6) fail_out("explore-needs-6-ok-rows(got-" k ")")
	split("0 125 250 500 1000 0", s, " ")
	for (i = 1; i <= 6; i++) if (stage[i] != s[i]) fail_out("explore-stage-order")
	bu = num(p99[1]) && num(p99[6])
	b = bu ? (p99[1] + 0 > p99[6] + 0 ? p99[1] + 0 : p99[6] + 0) : "none"
	printf "explore baseline p99 (larger of runs 1 and 6): %s ms (run1 %s, run6 %s)%s\n", fmt(b), fmt(p99[1]), fmt(p99[6]), bu ? "" : " -> the p99 condition cannot be used"
	for (i = 1; i <= 6; i += 5) if (non201[i] || drop[i]) printf "  note: baseline %s has non-201=%d dropped=%d (recorded; the L rule does not use it)\n", label[i], non201[i], drop[i]
	L = ""
	for (i = 2; i <= 5; i++) {
		why = ""
		if (non201[i] > 0) why = why " non-201=" non201[i]
		if (drop[i] > 0) why = why " dropped=" drop[i]
		if (bu && num(p99[i]) && p99[i] + 0 > 2 * b) why = why sprintf(" p99=%.3f>2x%.3f", p99[i], b)
		printf "  stage %s (%s): p99=%s ms non-201=%d dropped=%d -> %s\n", stage[i], label[i], fmt(p99[i]), non201[i], drop[i], why == "" ? "no anomaly" : "anomaly:" why
		if (why != "") anomaly_any = 1
		if (why != "" && L == "") L = stage[i]
	}
	if (L == "") L = 1000
	printf "proposed L = %s (%s); the owner confirms L before the reproduction\n", L, anomaly_any ? "lowest stage with an anomaly" : "no stage had an anomaly"
	printf "JUDGE mode=explore proposed_L=%s explore_anomaly=%s explore_base_p99=%s\n", L, anomaly_any ? "yes" : "no", fmt(b)
}

# 5.2: 재현 [0,L,0,L,0,L]
function repro(   i, s, bu, b, du, fu, ru, dall, fall, rall, nd, nf, nr, quiet, verdict, rep, why) {
	if (k != 6) fail_out("repro-needs-6-ok-rows(got-" k ")")
	split("0 " L " 0 " L " 0 " L, s, " ")
	for (i = 1; i <= 6; i++) if (stage[i] != s[i]) fail_out("repro-stage-order")
	# 기준 p99: 기준 실행 셋(1, 3, 5번째)의 최댓값. 여섯 실행 가운데 하나라도 p99가 없으면 지연은 판정에 쓰지 않는다.
	du = 1; for (i = 1; i <= 6; i++) if (!num(p99[i])) du = 0
	bu = num(p99[1]) && num(p99[3]) && num(p99[5])
	b = "none"
	if (bu) { b = p99[1] + 0; if (p99[3] + 0 > b) b = p99[3] + 0; if (p99[5] + 0 > b) b = p99[5] + 0 }
	# 기준 실행에 한 번이라도 나타난 실패·버려진 반복은 판정에 쓰지 않는다.
	fu = !(non201[1] || non201[3] || non201[5])
	ru = !(drop[1] || drop[3] || drop[5])
	printf "base p99 (max of baseline runs 1, 3, 5): %s ms (%s %s, %s %s, %s %s)\n", fmt(b), label[1], fmt(p99[1]), label[3], fmt(p99[3]), label[5], fmt(p99[5])
	for (i = 1; i <= 5; i += 2) printf "  baseline %s: non-201=%d dropped=%d\n", label[i], non201[i], drop[i]
	nd = nf = nr = 0; quiet = 1
	for (i = 2; i <= 6; i += 2) {
		if (du && p99[i] + 0 > 2 * b) nd++
		if (non201[i] > 0) nf++
		if (drop[i] > 0) nr++
		if (!(bu && num(p99[i]) && p99[i] + 0 <= 2 * b) || non201[i] > 0 || drop[i] > 0) quiet = 0
		printf "  L run %s: p99=%s ms (ratio %s, increase %s ms) non-201=%d dropped=%d\n", label[i], fmt(p99[i]), \
			(bu && num(p99[i]) && b > 0) ? sprintf("%.2f", p99[i] / b) : "n/a", (bu && num(p99[i])) ? sprintf("%+.3f", p99[i] - b) : "n/a", non201[i], drop[i]
	}
	dall = du && nd == 3; fall = fu && nf == 3; rall = ru && nr == 3
	printf "  delay: %s; fail: %s; drop: %s\n", \
		du ? nd "/3 L runs" : "not usable (a run has no p99)", \
		fu ? nf "/3 L runs" : "not usable (appears in a baseline run), " nf "/3 L runs", \
		ru ? nr "/3 L runs" : "not usable (appears in a baseline run), " nr "/3 L runs"
	rep = ""
	if (dall) rep = rep ",delay"
	if (fall) rep = rep ",fail"
	if (rall) rep = rep ",drop"
	rep = substr(rep, 2)
	if (rep != "") verdict = "clear-impact"
	else if (quiet) verdict = "not-observed"
	else {
		verdict = "unclear"
		why = ""
		if (!bu) why = why "; base p99 cannot be computed"
		if (!fu && nf > 0) why = why "; non-201 also in a baseline run"
		if (!ru && nr > 0) why = why "; dropped also in a baseline run"
		if (du && nd > 0 && nd < 3) why = why "; delay in " nd "/3 L runs"
		if (nf > 0 && nf < 3) why = why "; non-201 in " nf "/3 L runs"
		if (nr > 0 && nr < 3) why = why "; dropped in " nr "/3 L runs"
		if (du == 0 && bu) why = why "; an L run has no p99"
		printf "  unclear because:%s\n", substr(why, 2)
	}
	printf "verdict: %s%s\n", verdict, rep != "" ? " (reproduced: " rep ")" : ""
	printf "JUDGE mode=repro L=%s verdict=%s reproduced=%s base_p99=%s\n", L, verdict, rep == "" ? "none" : rep, fmt(b)
}

# 5.3: 대조 [C,C,C]. 재현에서 판정의 근거가 된 현상마다 같은 기준(재현의 기준 p99)으로 본다.
function control(   i, n, ph, j, cnt, none, res, out) {
	if (k != 3) fail_out("control-needs-3-ok-rows(got-" k ")")
	for (i = 1; i <= 3; i++) if (stage[i] != L) fail_out("control-stage")
	n = split(REPRODUCED, ph, ",")
	if (n == 0 || REPRODUCED == "none") fail_out("control-without-reproduced-phenomenon")
	out = ""
	for (j = 1; j <= n; j++) {
		cnt = 0; none = 0
		for (i = 1; i <= 3; i++) {
			if (ph[j] == "delay") { if (!num(p99[i]) || !num(BASE_P99)) none = 1; else if (p99[i] + 0 > 2 * BASE_P99) cnt++ }
			else if (ph[j] == "fail") { if (non201[i] > 0) cnt++ }
			else if (ph[j] == "drop") { if (drop[i] > 0) cnt++ }
			else fail_out("unknown-phenomenon-" ph[j])
		}
		if (none) res = "unclear"
		else if (cnt == 3) res = "also-in-control"
		else if (cnt == 0) res = "only-in-reproduction"
		else res = "unclear"
		printf "  %s: %s/3 control runs%s -> %s\n", ph[j], none ? "n/a" : cnt, none ? " (a run has no p99)" : "", res
		out = out "," ph[j] ":" res
	}
	for (i = 1; i <= 3; i++) printf "  control run %s: p99=%s ms non-201=%d dropped=%d\n", label[i], fmt(p99[i]), non201[i], drop[i]
	printf "JUDGE mode=control L=%s base_p99=%s result=%s\n", L, fmt(BASE_P99), substr(out, 2)
}
