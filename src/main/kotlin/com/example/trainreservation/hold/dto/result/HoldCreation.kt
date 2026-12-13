package com.example.trainreservation.hold.dto.result

sealed interface HoldCreation {
    data class Created(val hold: HoldResult) : HoldCreation

    // 명세 5절: 재전송에는 기존 기록의 현재 상태를 돌려준다. 좌석은 기존 선점의 것이다.
    data class Existing(val hold: HoldResult) : HoldCreation

    data class Rejected(val reason: HoldRejection) : HoldCreation
}

enum class HoldRejection {
    INVALID_SEATS,
    SEAT_TAKEN,
    USER_LIMIT_EXCEEDED,
    REQUEST_KEY_CONFLICT,
    TRAIN_NOT_FOUND,
}
