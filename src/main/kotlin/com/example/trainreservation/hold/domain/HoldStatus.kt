package com.example.trainreservation.hold.domain

// 상태 이름은 명세 3절을 그대로 쓴다.
enum class HoldStatus { ACTIVE, PAYING, CONFIRMED, EXPIRED, CANCELLED }

// 명세 I2: 한도에 드는 것은 ACTIVE, PAYING, CONFIRMED 선점이다.
val SEAT_OWNING_STATUSES = listOf(HoldStatus.ACTIVE, HoldStatus.PAYING, HoldStatus.CONFIRMED)
