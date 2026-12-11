# 실험 12 3.5: 일반 집단의 측정 창 백분위수. load.js가 일반 집단의 요청마다 남긴 줄을 읽는다.
# 입력 줄: GEN <반복 번호> <요청 시작(본 실행 시작부터 초)> <결과> <응답 시간 ms>   (run.sh가 k6 출력에서 이 부분만 뽑아 넘긴다)
# 사용: gawk -v FROM=5 -v TO=55 -f perf/hot/window.awk gen-lines.txt
#   FROM <= 요청 시작 < TO 이고 결과가 201인 요청의 응답 시간으로 p50, p95, p99, 최대, 표본 수를 낸다.
#   FROM, TO를 주지 않으면 창 없이 모든 201로 낸다(짧은 시험의 참고값, 실험 12 4.4).
# 백분위수는 최근접 순위(nearest-rank)다: 오름차순 n개 가운데 ceil(p/100 × n)번째. 750개면 p99는 743번째(8번째로 느린 값)다.
# 출력 한 줄: lines=<GEN 줄 수> starts_in_window=<창 안 시작 수> n=<창 안 201 수> p50=… p95=… p99=… max=… (n=0이면 값은 none)
function rank(p,   r) { r = int(p / 100 * n); if (r < p / 100 * n) r++; if (r < 1) r = 1; return v[r] }
BEGIN { windowed = (FROM != "" && TO != "") }
$1 == "GEN" && NF == 5 {
	lines++
	if (windowed && !($3 + 0 >= FROM + 0 && $3 + 0 < TO + 0)) next
	starts++
	if ($4 == "201") v[++n] = $5 + 0
}
END {
	printf "lines=%d starts_in_window=%d n=%d", lines, starts, n
	if (n == 0) { printf " p50=none p95=none p99=none max=none\n"; exit }
	asort(v)
	printf " p50=%.3f p95=%.3f p99=%.3f max=%.3f\n", rank(50), rank(95), rank(99), v[n]
}
