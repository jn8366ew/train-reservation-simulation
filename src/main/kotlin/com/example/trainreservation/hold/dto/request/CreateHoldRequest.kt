package com.example.trainreservation.hold.dto.request

// 명세 16절 좌석 목록. 누락은 null로 받아 INVALID_SEATS로 거절한다.
// 원소를 String?으로 받는 이유: null 원소가 형식 검증까지 와서 INVALID_SEATS가 되게 하기 위해서다. String으로 두면 null이 검사 없이 들어올 수 있다.
data class CreateHoldRequest(val seats: List<String?>?)
