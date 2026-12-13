package com.example.trainreservation.payment.domain

// 처리 중, 응답 없음, 요청 오류는 전이가 같아 INDETERMINATE 하나로 묶는다(명세 1절 "결과 불명").
enum class PaymentResult { APPROVED, DECLINED, INDETERMINATE }
