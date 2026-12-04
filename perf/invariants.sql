-- 실험 5, 6: 반복이 끝날 때마다 실행한다. 불변 조건은 InvariantCheck(테스트 코드)의 I1, I2, I9와 같은 SQL이다.
-- 위반이 있으면 위반 행을 출력한다. 위반이 없으면 violation 줄이 나오지 않는다.
-- 1인 한도(I2의 4)는 application.yaml의 reservation.user-seat-limit 값이다.
\pset tuples_only on
\pset format unaligned

select 'violation I1: train ' || t.id from train t
left join (
    select train_id,
           sum(case when status in ('ACTIVE', 'PAYING') then seats else 0 end) as held,
           sum(case when status = 'CONFIRMED' then seats else 0 end) as confirmed
    from hold group by train_id
) h on h.train_id = t.id
where t.available_seats < 0
   or t.available_seats + coalesce(h.held, 0) + coalesce(h.confirmed, 0) <> t.total_seats;

select 'violation I2: user ' || user_id || ', train ' || train_id from hold
where status in ('ACTIVE', 'PAYING', 'CONFIRMED')
group by user_id, train_id
having sum(seats) > 4;

select 'violation I9: user ' || user_id || ', key ' || request_key from hold
group by user_id, request_key having count(*) > 1
union all
select 'violation I9: hold ' || hold_id || ', key ' || request_key from payment_attempt
group by hold_id, request_key having count(*) > 1;

-- k6가 센 성공 수와 대조할 값. 열차마다 선점 행 수, 선점 좌석 합, 줄어든 재고.
select 'train ' || t.id || ': holds=' || count(h.id) || ', held_seats=' || coalesce(sum(h.seats), 0)
       || ', sold=' || (t.total_seats - t.available_seats)
from train t left join hold h on h.train_id = t.id
group by t.id, t.total_seats, t.available_seats
order by t.id;

-- 서버 쪽 참고값. 생성 시각 열은 없다. expires_at은 선점을 저장하기 직전에 읽은 시계 + 선점 유지 시간이다.
-- 그 시계를 읽는 시점이 방식마다 다르다. 비관적 락 방식은 열차 행의 락을 얻은 뒤이고,
-- 조건부 UPDATE 방식은 권고 락을 얻은 뒤, 열차 행의 락(조건부 UPDATE)보다 앞이다(ADR 0009).
-- 그래서 두 방식의 이 값은 같은 것을 재지 않는다. 방식마다 참고로만 적고, 방식끼리의 매진 시간 비교는 k6 쪽 값으로 한다.
select 'train 1 first-to-1000th hold (s): ' ||
       coalesce(round(extract(epoch from (max(expires_at) - min(expires_at)))::numeric, 3)::text, 'n/a')
from (select expires_at from hold where train_id = 1 order by expires_at limit 1000) x;
