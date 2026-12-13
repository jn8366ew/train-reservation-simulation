package com.example.trainreservation.hold.dto.command

// 명세 2절 선점 생성의 입력. seats는 받은 그대로다. 형식 검증(명세 8절 판정 1)은 서비스가 한다.
data class CreateHoldCommand(val userId: String, val trainId: Long, val seats: List<String?>, val requestKey: String)
