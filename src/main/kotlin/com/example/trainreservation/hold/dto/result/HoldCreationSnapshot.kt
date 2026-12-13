package com.example.trainreservation.hold.dto.result

import com.example.trainreservation.train.domain.GradeUnitPrices
import com.example.trainreservation.train.domain.SeatGrade

// 선점 생성의 읽기 단계가 읽은 값. existing은 같은 사용자·요청 키의 기존 선점이다.
// unitPrices가 null이면 열차가 없다. seats는 요청한 좌석 가운데 그 열차에 있는 것이고, 문장 2를 읽지 않았으면 비어 있다.
class HoldCreationSnapshot(val existing: HoldResult?, val unitPrices: GradeUnitPrices?, val seats: List<SeatRow>)

// 명세 8절 판정 4에서 얻는 좌석의 id와 등급. 등급은 금액 계산에서 그 좌석의 단가를 고르는 데 쓴다.
class SeatRow(val id: Long, val grade: SeatGrade)
