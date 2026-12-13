package com.example.trainreservation.hold.dto.result

sealed interface HoldCancellation {
    // 좌석은 취소한 선점의 원래 좌석이다. 반환 뒤에도 연결이 남아 읽을 수 있다(명세 I1 (다)).
    data class Cancelled(val hold: HoldResult) : HoldCancellation

    // 명세 5절: 이미 취소된 선점을 다시 취소하면 아무것도 바뀌지 않는다.
    data class Unchanged(val hold: HoldResult) : HoldCancellation

    data class Rejected(val reason: CancelRejection) : HoldCancellation
}

enum class CancelRejection { HOLD_NOT_FOUND, NOT_OWNER, NOT_CANCELLABLE }
