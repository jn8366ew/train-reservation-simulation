package com.example.trainreservation.hold.controller

import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldRejection
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

// 명세 16절: 좌석 목록을 읽을 수 없으면(배열이 아닌 값 등) 잘못된 좌석 목록이다.
// 본문이 있는 요청은 선점 생성뿐이다. 범위를 HoldController로 좁혀 다른 기능의 읽기 실패를 INVALID_SEATS로 바꾸지 않는다.
@RestControllerAdvice(assignableTypes = [HoldController::class])
class HoldRequestBodyAdvice {
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadable(): ResponseEntity<Any> = HoldCreation.Rejected(HoldRejection.INVALID_SEATS).toResponseEntity()
}
