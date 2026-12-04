-- 실험 5, 6: 반복마다 데이터를 다시 넣는다. 열차 ID는 반복마다 같다.
-- 실행 전에 처리 중인 요청이 없는지 확인한다(실험 5 문서의 실행 절차).
truncate reservation, payment_attempt, hold, train restart identity;

-- 측정용 열차는 모두 1,000석이다(ADR 0009). 2번은 쓰지 않는다(8-2의 성공 경로의 한계용이었다).
-- 1: 목표 장면, 몰리지 않을 때. 3: 예열용(성공 약 1,000건 뒤 거절 약 500건). 4: 천장(잔여 좌석 조회). 5: 처음부터 매진.
insert into train (id, total_seats, available_seats, unit_price) values
    (1, 1000, 1000, 10000),
    (3, 1000, 1000, 10000),
    (4, 1000, 1000, 10000),
    (5, 1000, 0, 10000);

-- 열차 5: I1(잔여 + 선점 = 총 좌석)을 지키도록 서로 다른 사용자의 ACTIVE 1석 선점 1,000건을 함께 넣는다.
-- 만료 작업은 측정 중 꺼져 있다. 만료 시각은 측정이 끝난 뒤로 둔다.
insert into hold (train_id, user_id, seats, status, expires_at, request_key)
select 5, 'soldout-' || g, 1, 'ACTIVE', now() + interval '1 day', 'soldout'
from generate_series(1, 1000) as g;
