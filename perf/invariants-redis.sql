-- 실험 7(ADR 0010): Redis 방식의 반복이 끝날 때마다 실행한다. perf/invariants.sql의 Redis 방식 판이다.
-- Redis 방식은 열차 행의 잔여(available_seats)를 고치지 않으므로 I1 대신 ADR 0010 "불변 조건"의 식을 쓴다.
--   T = 총 좌석, S = ACTIVE + PAYING + CONFIRMED 선점의 좌석 합, R = Redis의 잔여.  0 <= S <= T, 0 <= R <= T - S, Δ = T - S - R
-- 이 파일은 DB 쪽(I2, I9, S의 범위, 열차별 T와 S)만 본다. R은 perf/run-all.sh가 Redis에서 읽어 이 파일의 열차별 줄과 맞춘다.
-- 위반이 있으면 violation 줄이 나온다. I2, I9는 perf/invariants.sql과 같은 SQL이다. 1인 한도 4는 application.yaml의 값이다.
\pset tuples_only on
\pset format unaligned

select 'violation S: train ' || id || ' S=' || s || ' T=' || total_seats from (
    select t.id, t.total_seats,
           coalesce(sum(h.seats) filter (where h.status in ('ACTIVE', 'PAYING', 'CONFIRMED')), 0) as s
    from train t left join hold h on h.train_id = t.id
    group by t.id, t.total_seats
) x
where s < 0 or s > total_seats;

select 'violation I2: user ' || user_id || ', train ' || train_id from hold
where status in ('ACTIVE', 'PAYING', 'CONFIRMED')
group by user_id, train_id
having sum(seats) > 4;

select 'violation I9: user ' || user_id || ', key ' || request_key from hold
group by user_id, request_key having count(*) > 1
union all
select 'violation I9: hold ' || hold_id || ', key ' || request_key from payment_attempt
group by hold_id, request_key having count(*) > 1;

-- k6가 센 성공 수와 대조할 값과 R을 맞출 값. 열차마다 선점 행 수, 선점 좌석 합, T, S.
-- sold는 perf/invariants.sql의 열과 이름을 맞춘 것으로, Redis 방식에서는 S다(열차 행의 잔여를 쓰지 않는다).
select 'train ' || t.id || ': holds=' || count(h.id) || ', held_seats=' || coalesce(sum(h.seats), 0)
       || ', sold=' || coalesce(sum(h.seats) filter (where h.status in ('ACTIVE', 'PAYING', 'CONFIRMED')), 0)
       || ', T=' || t.total_seats
       || ', S=' || coalesce(sum(h.seats) filter (where h.status in ('ACTIVE', 'PAYING', 'CONFIRMED')), 0)
from train t left join hold h on h.train_id = t.id
group by t.id, t.total_seats
order by t.id;

-- 서버 쪽 참고값(perf/invariants.sql과 같은 SQL). Redis 방식에서 expires_at은 확보와 권고 락을 지난 뒤 쓰기 트랜잭션에서 읽은 시계다.
-- 방식마다 재는 것이 다르므로 참고로만 적고, 방식끼리의 매진 시간 비교는 k6 쪽 값으로 한다.
select 'train 1 first-to-1000th hold (s): ' ||
       coalesce(round(extract(epoch from (max(expires_at) - min(expires_at)))::numeric, 3)::text, 'n/a')
from (select expires_at from hold where train_id = 1 order by expires_at limit 1000) x;
