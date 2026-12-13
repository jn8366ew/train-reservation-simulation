package com.example.trainreservation.common.web

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.http.ResponseEntity
import kotlin.test.assertEquals

// 서버 없이 변환 함수만 확인한다. 기대값은 명세 16절의 응답 코드 표에서 옮겼다. 모든 기능이 함께 쓰는 헤더 거절의 것이다.
class HeaderResponseMappingTest {

    data class Case(val name: String, val response: ResponseEntity<Any>, val status: Int, val code: String?) {
        override fun toString() = name
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `16절 응답 코드 - 서비스 결과를 응답 코드와 사유 코드로 바꾼다`(case: Case) {
        assertEquals(case.status, case.response.statusCode.value())
        assertEquals(case.code, (case.response.body as? ErrorResponse)?.code)
    }

    companion object {
        @JvmStatic
        fun cases() = listOf(
            Case("사용자 ID 누락", HeaderRejection.MISSING_USER_ID.toResponseEntity(), 400, "MISSING_USER_ID"),
            Case("요청 키 누락", HeaderRejection.MISSING_REQUEST_KEY.toResponseEntity(), 400, "MISSING_REQUEST_KEY"),
            Case("헤더 값 100자 초과", HeaderRejection.INVALID_HEADER.toResponseEntity(), 400, "INVALID_HEADER"),
        )
    }
}
