package com.example.trainreservation.common.web

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity

// 명세 16절 헤더 검사의 거절 사유. 이름이 그대로 공개 코드다.
enum class HeaderRejection { MISSING_USER_ID, MISSING_REQUEST_KEY, INVALID_HEADER }

fun HeaderRejection.toResponseEntity(): ResponseEntity<Any> = errorResponse(HttpStatus.BAD_REQUEST, name)
