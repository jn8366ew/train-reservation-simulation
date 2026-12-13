package com.example.trainreservation.payment.domain

// 상태 이름은 명세 3절을 그대로 쓴다.
enum class PaymentAttemptStatus { PENDING, UNKNOWN, SUCCEEDED, FAILED }
