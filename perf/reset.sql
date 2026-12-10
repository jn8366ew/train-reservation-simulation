-- 실험 11(13-8 관측): 패턴마다 같은 빈 상태를 만든다. perf/run-all.sh가 seat_obs에 실행한다.
-- 실행 전에 애플리케이션이 내려가 있고 seat_obs에 train-reservation 세션이 없어야 한다(run-all.sh가 확인한다).
-- 중간에 실패하면 아무것도 바뀌지 않게 전체를 한 트랜잭션으로 묶는다. 호출 측이 -v ON_ERROR_STOP=1을 빠뜨려도 첫 오류에서 멈춘다.
\set ON_ERROR_STOP on

begin;

-- DB 이름 확인을 가장 먼저 한다. 옛 기록용 묶음처럼 -d perf로 잘못 불러도 보존 대상인 perf DB(결정 10)를 비우지 않게 하려는 것이다.
-- 문구는 이 파일에만 있다. 거절 시험은 이 문구로 이름 확인이 작동했는지 가린다(테이블 부재나 읽기 전용 위반의 실패와 구분한다).
do $$
begin
    if current_database() <> 'seat_obs' then
        raise exception 'reset.sql: database name mismatch (connected to %, expected seat_obs)', current_database();
    end if;
end
$$;

truncate reservation, payment_attempt, hold_seat, seat, hold, train, mock_pg.payment restart identity;

-- 열차 1은 관측용, 2는 예열용이다. 둘 다 1,000석이고 단가는 시드와 같다(일반 30,000, 특등 50,000).
insert into train (id, total_seats, unit_price, first_class_unit_price) values
    (1, 1000, 30000, 50000),
    (2, 1000, 30000, 50000);

-- 좌석 2,000행: 열차마다 A~T호차 × 1~50번, A~E호차가 특등이다(13단계 계획 246행의 꼴).
-- restart identity와 이 순서 때문에 좌석 id는 패턴마다 같다(열차 1의 A1 = 1, A50 = 50).
insert into seat (train_id, car, no, grade)
select t.id, chr(64 + c), n, case when c <= 5 then 'FIRST' else 'STANDARD' end
from (values (1), (2)) as t(id)
cross join generate_series(1, 20) as c
cross join generate_series(1, 50) as n
order by t.id, c, n;

commit;

-- 끝 표시. 커밋까지 간 실행에서만 나온다. 호출 측은 종료 코드 0, 이 줄, 초기 좌석 수를 함께 확인한다.
\echo reset-done
