package com.example.trainreservation.hold

// 선점 생성의 트랜잭션 부분이다(ADR 0009 "바꿔 끼울 자리"). HoldService가 트랜잭션 밖에서 부른다.
// 같은 요청 키의 고유 제약 위반은 예외로 내보내고, HoldService가 처리한다.
// 구현은 조건부 UPDATE 방식 하나다. 13-4에서 좌석 방식으로 바뀌는 자리라 인터페이스로 둔다.
interface HoldCreator {
	fun create(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation
}

// 명세 I2: 한도에 드는 것은 ACTIVE, PAYING, CONFIRMED 선점이다.
internal val SEAT_OWNING_STATUSES = listOf(HoldStatus.ACTIVE, HoldStatus.PAYING, HoldStatus.CONFIRMED)
