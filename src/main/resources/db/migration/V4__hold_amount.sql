-- 명세 9절 1단계: 결제 금액은 선점에 저장된 금액을 읽어 정한다. 선점을 만들 때 기록하고 이후 바뀌지 않는다(명세 2절).
-- 기본값을 두지 않는다. 금액 없이 들어오는 선점을 DB가 막는다.
alter table hold add column amount bigint not null check (amount >= 0);
