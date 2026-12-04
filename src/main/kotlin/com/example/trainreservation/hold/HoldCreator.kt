package com.example.trainreservation.hold

// 선점 생성의 트랜잭션 부분이다(ADR 0009 "바꿔 끼울 자리"). HoldService가 트랜잭션 밖에서 부른다.
// 같은 요청 키의 고유 제약 위반은 예외로 내보내고, HoldService가 처리한다.
// 설정 reservation.hold-creation으로 구현 하나를 고른다. 한 애플리케이션은 한 방식만 쓴다(명세 8절).
interface HoldCreator {
	fun create(userId: String, trainId: Long, seats: Int, requestKey: String): HoldCreation
}
