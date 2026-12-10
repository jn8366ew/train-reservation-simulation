-- 실험 11(13-8 관측): 애플리케이션 종료 뒤 seat_obs에 실행한다. 불변 조건과 열차 1의 집계를 한 파일에서 낸다.
-- 사용: psql -X -U perf -d seat_obs -q -v ON_ERROR_STOP=1 -v range=<all|car-A> -f - < perf/invariants.sql
-- 출력 순서: "range <값>" -> 위반 행("violation <이름>: ...", 없으면 0줄) -> invariants-done -> 집계 한 줄 -> tally-done(마지막 줄)
-- 위반 0은 종료 코드 0이고 두 끝 표시가 이 순서로 나온 실행에서만 인정한다. 출력이 비었거나 표시가 없으면 "SQL 실패"다.
\set ON_ERROR_STOP on
\pset tuples_only on
\pset format unaligned

-- 불변 조건과 집계를 같은 스냅숏에서 읽는다. 읽기만 한다.
begin transaction isolation level repeatable read, read only;

-- 범위 인자를 세션 설정으로 옮겨 아래 질의와 이름 확인이 함께 쓴다. -v range를 주지 않으면 이 줄이 문법 오류로 멈춘다.
select 'range ' || set_config('obs.range', :'range', false);

-- reset.sql과 같은 DB 이름 확인. 위반 0이 다른 DB(특히 perf)의 결과로 잘못 읽히지 않게 한다.
do $$
begin
    if current_database() <> 'seat_obs' then
        raise exception 'invariants.sql: database name mismatch (connected to %, expected seat_obs)', current_database();
    end if;
    if current_setting('obs.range') not in ('all', 'car-A') then
        raise exception 'invariants.sql: range must be all or car-A (got %)', current_setting('obs.range');
    end if;
end
$$;

-- ---------------------------------------------------------------- 불변 조건
-- InvariantCheck(src/test/.../support/InvariantCheck.kt)의 질의를 그대로 옮겼다. 다른 점은 앞에 붙는 'violation <이름>: '과 I2의 한도 값뿐이다.
-- I3, I5, I7은 변경 이력이 필요해 공용 검사에도 없다. I8은 가짜 PG 구현(mock_pg.payment)을 읽는다. 관측은 결제하지 않으므로 이 테이블은 비어 있다.

select 'violation I1 (가): ' || 'train ' || t.id from train t
where (select count(*) from seat s where s.train_id = t.id) <> t.total_seats;

select 'violation I1 (나): ' || 'seat ' || seat_id from hold_seat
where active
group by seat_id having count(*) > 1;

select 'violation I1 (다): ' || 'hold ' || h.id from hold h
where (select count(*) from hold_seat hs where hs.hold_id = h.id) <> h.seats;

select 'violation I1 (라): ' || 'hold ' || h.id || ', seat ' || hs.seat_id from hold_seat hs
join hold h on h.id = hs.hold_id
where hs.active <> (h.status in ('ACTIVE', 'PAYING', 'CONFIRMED'));

select 'violation I1 (마): ' || 'hold ' || h.id || ', seat ' || s.id from hold_seat hs
join hold h on h.id = hs.hold_id
join seat s on s.id = hs.seat_id
where s.train_id <> h.train_id;

-- 1인 한도 4는 application.yaml의 reservation.user-seat-limit 값이다. 관측 실행은 그 값을 바꾸지 않는다.
select 'violation I2: ' || 'user ' || user_id || ', train ' || train_id from hold
where status in ('ACTIVE', 'PAYING', 'CONFIRMED')
group by user_id, train_id
having sum(seats) > 4;

select 'violation I4: ' || 'hold ' || h.id from hold h
where (select count(*) from payment_attempt a
       where a.hold_id = h.id and a.status in ('PENDING', 'UNKNOWN')) > 1
   or (h.status = 'PAYING' and not exists (
           select 1 from payment_attempt a
           where a.id = h.current_attempt_id and a.hold_id = h.id and a.status in ('PENDING', 'UNKNOWN')))
   or (h.status in ('ACTIVE', 'CONFIRMED', 'EXPIRED', 'CANCELLED') and exists (
           select 1 from payment_attempt a
           where a.hold_id = h.id and a.status in ('PENDING', 'UNKNOWN')));

select 'violation I6: ' || 'hold ' || h.id from hold h
where (select count(*) from payment_attempt a where a.hold_id = h.id and a.status = 'SUCCEEDED') > 1
   or (h.status = 'CONFIRMED' and (select count(*) from reservation r where r.hold_id = h.id) <> 1);

select 'violation I8: ' || 'attempt ' || attempt_id from mock_pg.payment
group by attempt_id having sum(approval_count) > 1;

select 'violation I9: ' || 'user ' || user_id || ', key ' || request_key from hold
group by user_id, request_key having count(*) > 1
union all
select 'violation I9: ' || 'hold ' || hold_id || ', key ' || request_key from payment_attempt
group by hold_id, request_key having count(*) > 1;

select 'violation I10: ' || 'hold ' || h.id from hold h
join train t on t.id = h.train_id
where h.amount <> (
    select coalesce(sum(case s.grade when 'FIRST' then t.first_class_unit_price
                                     when 'STANDARD' then t.unit_price end), 0)
    from hold_seat hs join seat s on s.id = hs.seat_id
    where hs.hold_id = h.id
);

\echo invariants-done

-- ---------------------------------------------------------------- 집계(열차 1, 실험 11 3.2)
-- 범위: all은 A~T 전체, car-A는 A호차(A1~A50)다. 한 호차 패턴의 범위 밖 연결은 0이어야 한다.
-- 매진 판정은 커밋된 선점 수(holds)로 한다. 한 호차 패턴의 매진 = holds 25, active_links 50, links_out_of_range 0.
-- expires_span_s는 열차 1 선점의 expires_at 최대 - 최소(초)다. 선점을 저장한 시각의 폭이고 참고값이다(선점이 없으면 none).
-- train2_holds는 예열이 남긴 선점 수다(참고값).
select 'tally train=1'
    || ' holds=' || (select count(*) from hold where train_id = 1)
    || ' holds_active=' || (select count(*) from hold where train_id = 1 and status = 'ACTIVE')
    || ' links=' || (select count(*) from hold_seat hs join hold h on h.id = hs.hold_id where h.train_id = 1)
    || ' active_links=' || (select count(*) from hold_seat hs join hold h on h.id = hs.hold_id where h.train_id = 1 and hs.active)
    || ' active_in_range=' || (select count(*) from hold_seat hs join seat s on s.id = hs.seat_id
                               where s.train_id = 1 and hs.active
                                 and (current_setting('obs.range') = 'all' or s.car = 'A'))
    || ' links_out_of_range=' || (select count(*) from hold_seat hs join seat s on s.id = hs.seat_id
                                  where s.train_id = 1
                                    and not (current_setting('obs.range') = 'all' or s.car = 'A'))
    || ' expires_span_s=' || coalesce((select round(extract(epoch from (max(expires_at) - min(expires_at)))::numeric, 3)::text
                                       from hold where train_id = 1 having count(*) > 0), 'none')
    || ' train2_holds=' || (select count(*) from hold where train_id = 2);

commit;

\echo tally-done
