package com.example.trainreservation.hold.dto.result

sealed interface HoldLookup {
    // 좌석은 그 선점의 원래 좌석이다. 취소·만료 뒤에도 연결이 남아 읽을 수 있다(명세 I1 (다)).
    data class Found(val hold: HoldResult) : HoldLookup

    data class Rejected(val reason: LookupRejection) : HoldLookup
}

// 서비스 결과에서는 두 사유를 구분하고, 응답에서만 같은 404로 합친다(명세 16절).
enum class LookupRejection { HOLD_NOT_FOUND, NOT_OWNER }
