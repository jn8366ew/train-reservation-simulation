-- 실험 12(14단계): 애플리케이션 종료 뒤 seat_hot에 실행한다. 불변 조건과 열차 1·2의 집계를 한 파일에서 낸다.
-- 사용: psql -X -U perf -d seat_hot -q -v ON_ERROR_STOP=1 -f - < perf/hot/invariants.sql
-- 출력 순서: 위반 행("violation <이름>: ...", 없으면 0줄) -> invariants-done -> 집계 한 줄 -> tally-done(마지막 줄)
-- 위반 0은 종료 코드 0이고 두 끝 표시가 이 순서로 나온 실행에서만 인정한다. 출력이 비었거나 표시가 없으면 "SQL 실패"다.
\set ON_ERROR_STOP on
\pset tuples_only on
\pset format unaligned

-- 불변 조건과 집계를 같은 스냅숏에서 읽는다. 읽기만 한다.
begin transaction isolation level repeatable read, read only;

-- reset.sql과 같은 DB 이름 확인. 위반 0이 다른 DB(perf, seat_obs)의 결과로 잘못 읽히지 않게 한다.
do $$
begin
    if current_database() <> 'seat_hot' then
        raise exception 'hot/invariants.sql: database name mismatch (connected to %, expected seat_hot)', current_database();
    end if;
end
$$;

-- ---------------------------------------------------------------- 불변 조건
-- 질의는 perf/invariants.sql(실험 11)과 같고, 그것은 InvariantCheck(src/test/.../support/InvariantCheck.kt)의 질의를 그대로 옮긴 것이다.
-- 다른 점은 앞에 붙는 'violation <이름>: '과 I2의 한도 값뿐이다. I3, I5, I7은 변경 이력이 필요해 공용 검사에도 없다.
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

-- ---------------------------------------------------------------- 집계(실험 12 5.1)
-- holds_train1: 열차 1의 선점 수(준비 사용자 2 + 일반 집단의 201이 기대값이다. 참고값이고 판정에 쓰지 않는다).
-- hot_seats_held_by_prep: 열차 1의 A1~A8 가운데 준비 사용자의 활성 연결이 있는 좌석 수(8이어야 한다).
-- 준비 사용자의 사용자 ID는 run.sh가 정하며 '-prep-'를 포함한다.
select 'tally'
    || ' holds_train1=' || (select count(*) from hold where train_id = 1)
    || ' active_links_train1=' || (select count(*) from hold_seat hs join hold h on h.id = hs.hold_id where h.train_id = 1 and hs.active)
    || ' hot_seats_held_by_prep=' || (select count(distinct s.id) from hold_seat hs
                                       join hold h on h.id = hs.hold_id
                                       join seat s on s.id = hs.seat_id
                                       where s.train_id = 1 and s.car = 'A' and s.no between 1 and 8
                                         and hs.active and h.user_id like '%-prep-%')
    || ' holds_train2=' || (select count(*) from hold where train_id = 2);

commit;

\echo tally-done
