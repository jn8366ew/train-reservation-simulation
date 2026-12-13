package com.example.trainreservation.common.web

import org.springframework.http.ResponseEntity

// 명세 16절의 헤더 이름
const val USER_ID_HEADER = "X-User-Id"
const val REQUEST_KEY_HEADER = "Idempotency-Key"

// 명세 16절: 헤더 값의 길이 상한. 컬럼 크기(varchar(100))와 같다. 넘는 값이 DB에서 500이 되지 않게 먼저 막는다.
private const val MAX_HEADER_LENGTH = 100

// 명세 16절: 헤더가 없거나 비었으면 서비스에 닿기 전에 400으로 거절한다. 사용자 ID를 먼저 본다. 통과하면 null이다.
// 람다를 받지 않는 함수로 둔다. suspend 컨트롤러 함수(ADR 0012)도 같은 검사를 쓰기 위해서다.
fun headerRejection(userId: String?, requestKey: String?, needsRequestKey: Boolean): ResponseEntity<Any>? {
    if (userId.isNullOrBlank()) return HeaderRejection.MISSING_USER_ID.toResponseEntity()
    if (needsRequestKey && requestKey.isNullOrBlank()) {
        return HeaderRejection.MISSING_REQUEST_KEY.toResponseEntity()
    }
    if (userId.length > MAX_HEADER_LENGTH || (requestKey?.length ?: 0) > MAX_HEADER_LENGTH) {
        return HeaderRejection.INVALID_HEADER.toResponseEntity()
    }
    return null
}

// 통과한 값은 받은 문자열 그대로 쓴다(앞뒤 공백도 자르지 않는다).
// 거절이 없으면 사용자 ID는 비어 있지 않다.
fun withHeaders(
    userId: String?,
    requestKey: String?,
    needsRequestKey: Boolean,
    handle: (userId: String, requestKey: String?) -> ResponseEntity<Any>,
): ResponseEntity<Any> = headerRejection(userId, requestKey, needsRequestKey) ?: handle(userId!!, requestKey)
