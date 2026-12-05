package com.example.trainreservation.hold

// ADR 0010 "네 스크립트의 공통 조건": 예상한 검증 거절은 오류가 아니라 정해진 결과로 돌려준다.
// 같은 결과(재고 키 없음, 믿을 수 없음)가 여러 동작에 나오므로 동작마다 sealed 타입을 두고 결과 객체가 그 타입들을 함께 구현한다.
object RedisStockResult {

	sealed interface Reserve
	sealed interface Undo
	sealed interface Release
	sealed interface Availability

	// 새로 확보했거나, 같은 실행 번호의 기록이 이미 RESERVED다.
	data object Reserved : Reserve

	data object AlreadyUndone : Reserve, Undo

	data object NotEnough : Reserve

	data object ArgumentMismatch : Reserve

	data object NoStockKey : Reserve, Undo, Release, Availability

	data object Untrusted : Reserve, Undo, Release, Availability

	data object Undone : Undo

	data object NoRecord : Undo

	data object Released : Release

	data object AlreadyReleased : Release

	data class Available(val seats: Int) : Availability
}

// 정해진 결과가 아닌 응답(스크립트 오류, 알 수 없는 응답)이다. 불완전하게 실행됐을 수 있다(ADR 0010 "불완전 실행").
class SeatStoreScriptError(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
