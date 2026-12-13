package com.example.trainreservation.train.dto.result

import com.example.trainreservation.train.domain.SeatGrade
import com.example.trainreservation.train.domain.SeatNumber

// 좌석 조회의 한 줄. available은 활성 좌석 연결이 없다는 뜻이다(명세 16절). 점유자와 결제 진행 상태는 담지 않는다.
data class SeatResult(val number: SeatNumber, val grade: SeatGrade, val price: Long, val available: Boolean)
