package com.example.trainreservation.hold.controller

import com.example.trainreservation.common.web.errorResponse
import com.example.trainreservation.hold.dto.command.CreateHoldCommand
import com.example.trainreservation.hold.dto.request.CreateHoldRequest
import com.example.trainreservation.hold.dto.response.HoldResponse
import com.example.trainreservation.hold.dto.result.CancelRejection
import com.example.trainreservation.hold.dto.result.HoldCancellation
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldLookup
import com.example.trainreservation.hold.dto.result.HoldRejection
import com.example.trainreservation.hold.dto.result.HoldResult
import com.example.trainreservation.hold.dto.result.LookupRejection
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity

// 명세 16절의 응답 코드 표 가운데 선점 경로의 것. 서버 없이 테스트할 수 있게 순수 함수로 둔다.

// 좌석 목록이 없으면 null이다. 컨트롤러가 INVALID_SEATS로 거절한다.
fun CreateHoldRequest.toCommand(userId: String, trainId: Long, requestKey: String): CreateHoldCommand? =
    seats?.let { CreateHoldCommand(userId, trainId, it, requestKey) }

// 명세 16절: 첫 응답과 재전송의 코드는 같다.
fun HoldCreation.toResponseEntity(): ResponseEntity<Any> = when (this) {
    is HoldCreation.Created -> reply(HttpStatus.CREATED, hold.toResponse())

    is HoldCreation.Existing -> reply(HttpStatus.CREATED, hold.toResponse())

    is HoldCreation.Rejected -> when (reason) {
        HoldRejection.INVALID_SEATS -> errorResponse(HttpStatus.BAD_REQUEST, reason.name)
        HoldRejection.TRAIN_NOT_FOUND -> errorResponse(HttpStatus.NOT_FOUND, reason.name)
        HoldRejection.SEAT_TAKEN, HoldRejection.USER_LIMIT_EXCEEDED -> errorResponse(HttpStatus.CONFLICT, reason.name)
        HoldRejection.REQUEST_KEY_CONFLICT -> errorResponse(HttpStatus.UNPROCESSABLE_CONTENT, reason.name)
    }
}

fun HoldCancellation.toResponseEntity(): ResponseEntity<Any> = when (this) {
    is HoldCancellation.Cancelled -> reply(HttpStatus.OK, hold.toResponse())

    is HoldCancellation.Unchanged -> reply(HttpStatus.OK, hold.toResponse())

    is HoldCancellation.Rejected -> when (reason) {
        // 명세 16절: 소유자 아님도 대상 없음과 같은 404다. 남의 선점이 있다는 것을 드러내지 않게 사유 코드도 같다.
        CancelRejection.HOLD_NOT_FOUND, CancelRejection.NOT_OWNER -> errorResponse(HttpStatus.NOT_FOUND, HOLD_NOT_FOUND)

        CancelRejection.NOT_CANCELLABLE -> errorResponse(HttpStatus.CONFLICT, reason.name)
    }
}

// 명세 16절: 단건 조회는 선점 생성의 성공 응답과 같은 항목이다. 소유자 아님도 대상 없음과 같은 404, 같은 사유 코드다.
fun HoldLookup.toResponseEntity(): ResponseEntity<Any> = when (this) {
    is HoldLookup.Found -> reply(HttpStatus.OK, hold.toResponse())

    is HoldLookup.Rejected -> when (reason) {
        LookupRejection.HOLD_NOT_FOUND, LookupRejection.NOT_OWNER -> errorResponse(HttpStatus.NOT_FOUND, HOLD_NOT_FOUND)
    }
}

private const val HOLD_NOT_FOUND = "HOLD_NOT_FOUND"

// 명세는 좌석 순서를 정하지 않는다. 같은 선점이 늘 같은 순서로 보이게 생성·재전송·취소 모두 호차 → 번호의 숫자 오름차순으로 준다.
private fun HoldResult.toResponse() =
    HoldResponse(id, trainId, seats.sorted().map { it.toString() }, amount, status, expiresAt)

private fun reply(status: HttpStatus, body: Any): ResponseEntity<Any> = ResponseEntity.status(status).body(body)
