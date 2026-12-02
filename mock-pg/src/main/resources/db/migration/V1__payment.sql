-- 명세 11절: 모의 PG의 멱등 키와 결과를 모의 PG 자신의 DB에 둔다(ADR 0006). 열은 가짜 구현의 mock_pg.payment와 같다.
create table payment (
    idempotency_key varchar(100) primary key,
    attempt_id      bigint       not null,
    amount          bigint       not null,
    status          varchar(20)  not null check (status in ('PROCESSING', 'APPROVED', 'DECLINED')),
    approval_count  int          not null default 0
);
