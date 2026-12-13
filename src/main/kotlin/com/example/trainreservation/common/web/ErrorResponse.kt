package com.example.trainreservation.common.web

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity

// 명세 16절: 거절 응답의 본문은 사유 코드 하나다. 모든 기능의 거절 응답이 같은 형식을 쓴다.
data class ErrorResponse(val code: String)

fun errorResponse(status: HttpStatus, code: String): ResponseEntity<Any> =
    ResponseEntity.status(status).body(ErrorResponse(code))
