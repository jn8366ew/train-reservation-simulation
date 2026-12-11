-- 실험 12(14단계): 실행마다 같은 빈 상태를 만든다. perf/hot/run.sh가 seat_hot에 실행한다.
-- 실행 전에 애플리케이션이 내려가 있고 seat_hot에 train-reservation 세션이 없어야 한다(run.sh가 확인한다).
-- 중간에 실패하면 아무것도 바뀌지 않게 전체를 한 트랜잭션으로 묶는다. 호출 측이 -v ON_ERROR_STOP=1을 빠뜨려도 첫 오류에서 멈춘다.
\set ON_ERROR_STOP on

begin;

-- DB 이름 확인을 가장 먼저 한다. 다른 DB(보존 대상인 perf, 실험 11의 seat_obs)로 잘못 불러도 비우지 않게 하려는 것이다.
do $$
begin
    if current_database() <> 'seat_hot' then
        raise exception 'hot/reset.sql: database name mismatch (connected to %, expected seat_hot)', current_database();
    end if;
end
$$;

truncate reservation, payment_attempt, hold_seat, seat, hold, train, mock_pg.payment restart identity;

-- 열차 1은 측정용, 2는 예열용이다. 둘 다 1,000석이고 단가는 시드와 같다(일반 30,000, 특등 50,000).
insert into train (id, total_seats, unit_price, first_class_unit_price) values
    (1, 1000, 30000, 50000),
    (2, 1000, 30000, 50000);

-- 좌석 2,000행: 열차마다 A~T호차 × 1~50번, A~E호차가 특등이다(실험 11과 같은 꼴).
-- restart identity와 이 순서 때문에 좌석 id는 실행마다 같다(열차 1의 A1 = 1, A8 = 8, A9 = 9).
insert into seat (train_id, car, no, grade)
select t.id, chr(64 + c), n, case when c <= 5 then 'FIRST' else 'STANDARD' end
from (values (1), (2)) as t(id)
cross join generate_series(1, 20) as c
cross join generate_series(1, 50) as n
order by t.id, c, n;

commit;

-- 끝 표시. 커밋까지 간 실행에서만 나온다. 호출 측은 종료 코드 0, 이 줄, 초기 좌석 수를 함께 확인한다.
\echo reset-done
