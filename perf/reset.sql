-- 실험 5: 반복마다 데이터를 다시 넣는다. 열차 ID는 반복마다 같다.
-- 실행 전에 처리 중인 요청이 없는지 확인한다(실험 5 문서의 실행 절차).
truncate reservation, payment_attempt, hold, train restart identity;

-- 1: 목표 장면(1,000석). 2: 성공 경로의 한계(매진되지 않을 재고). 3: 예열용. 4: 천장(잔여 좌석 조회).
insert into train (id, total_seats, available_seats, unit_price) values
    (1, 1000, 1000, 10000),
    (2, 10000000, 10000000, 10000),
    (3, 10000000, 10000000, 10000),
    (4, 1000, 1000, 10000);
