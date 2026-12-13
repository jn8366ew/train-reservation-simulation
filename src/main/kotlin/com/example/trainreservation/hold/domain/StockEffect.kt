package com.example.trainreservation.hold.domain

// 전이가 좌석에 주는 효과. 선점의 취소·만료와 결제 결과 반영이 함께 쓴다.
enum class StockEffect {
    NONE,

    // 선점 −n, 판매 가능 +n
    RELEASE,

    // 선점 −n, 확정 +n
    CONFIRM,
}
