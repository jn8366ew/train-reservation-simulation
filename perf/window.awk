# 실험 5: k6의 요청별 기록(CSV, K6_CSV_TIME_FORMAT=unix_micro)에서 초당 처리 수와 매진까지 걸린 시간을 구한다.
# 사용: gawk -F, -f perf/window.awk perf/results/<RUN>.csv
#
# k6 CSV의 timestamp는 응답이 끝난 시각이다(실험 5 문서 환경 절에 확인 방법). 요청을 보낸 시각은 그 값에서 http_req_duration을 뺀다.
# 가운데 구간: 결과 종류마다 완료 시각으로 줄 세워 앞 10%와 뒤 10%를 버리고,
# 가운데 80%의 건수를 그 시간 폭(90% 지점의 시각 - 10% 지점의 시각)으로 나눈다.
# 매진까지 걸린 시간: 첫 요청을 보낸 시각부터 SOLD번째(기본 1,000번째) 201 응답이 끝난 시각까지.
# 보낸 시각의 폭과 가장 긴 공백: 보낸 시각을 줄 세워 이웃한 두 시각의 차이가 가장 큰 곳. 시간 기록을 조사하는 신호이고 판정에는 쓰지 않는다.
BEGIN { if (SOLD == "") SOLD = 1000 }

NR == 1 {
	for (i = 1; i <= NF; i++) col[$i] = i
	next
}

$col["metric_name"] == "http_req_duration" {
	end = $col["timestamp"] + 0
	start = end - $col["metric_value"] * 1000
	if (first_start == "" || start < first_start) first_start = start
	sends[++ns] = start
	if (last_end == "" || end > last_end) last_end = end
	s = $col["status"]
	if (s == "201" || s == "409" || s == "200") k = s
	else if (s == "0" && $col["error_code"] == "1050") k = "timeout"
	else if (s == "0") k = "conn"
	else if (s + 0 >= 500) k = "5xx"
	else k = "other"
	n[k]++
	t[k, n[k]] = end
}

END {
	printf "requests span (s): first send -> last response = %.3f\n", (last_end - first_start) / 1e6
	asort(sends)
	gap = 0; at = 0
	for (i = 2; i <= ns; i++) if (sends[i] - sends[i - 1] > gap) { gap = sends[i] - sends[i - 1]; at = sends[i - 1] }
	printf "sends: span=%.3fs (first send -> last send) longest gap=%.3fs at +%.3fs\n", (sends[ns] - sends[1]) / 1e6, gap / 1e6, (at - first_start) / 1e6
	delete sends
	for (k in n) {
		m = n[k]
		for (i = 1; i <= m; i++) a[i] = t[k, i]
		asort(a)
		line = sprintf("%-8s n=%d first=%.3fs last=%.3fs", k, m, (a[1] - first_start) / 1e6, (a[m] - first_start) / 1e6)
		lo = int(0.1 * m) + 1
		hi = int(0.9 * m)
		if (m >= 10 && a[hi] > a[lo]) {
			line = line sprintf(" middle80: %d responses in %.3fs = %.1f/s (from %.3fs to %.3fs)", hi - lo, (a[hi] - a[lo]) / 1e6, (hi - lo) / ((a[hi] - a[lo]) / 1e6), (a[lo] - first_start) / 1e6, (a[hi] - first_start) / 1e6)
		} else {
			line = line " middle80: n/a"
		}
		if (k == "201" && m >= SOLD) line = line sprintf(" sellout(%dth 201)=%.3fs", SOLD, (a[SOLD] - first_start) / 1e6)
		print line
		delete a
	}
}
