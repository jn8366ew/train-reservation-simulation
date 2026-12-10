-- 13-6(ADR 0013 결정 8): 열차에 등급마다 단가를 하나씩 둔다. 일반 단가는 기존 unit_price, 특등 단가는 이 열이다.
-- 기본값을 두지 않는다. 단가 없이 들어오는 열차를 DB가 막는다. 옮길 값이 없으므로 백필하지 않는다(결정 10).
alter table train add column first_class_unit_price bigint not null check (first_class_unit_price >= 0);
