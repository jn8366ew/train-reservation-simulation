-- 명세 11절: 모의 PG의 멱등 키와 결과는 애플리케이션과 다른 스키마에 둔다.
create schema mock_pg;

create table mock_pg.payment (
    idempotency_key varchar(100) primary key,
    attempt_id      bigint       not null,
    amount          bigint       not null,
    status          varchar(20)  not null check (status in ('PROCESSING', 'APPROVED', 'DECLINED')),
    approval_count  int          not null default 0
);
