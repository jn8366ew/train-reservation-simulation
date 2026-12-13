package com.example.trainreservation.hold.controller

import com.example.trainreservation.common.web.REQUEST_KEY_HEADER
import com.example.trainreservation.common.web.USER_ID_HEADER
import com.example.trainreservation.common.web.withHeaders
import com.example.trainreservation.hold.dto.request.CreateHoldRequest
import com.example.trainreservation.hold.dto.result.HoldCreation
import com.example.trainreservation.hold.dto.result.HoldRejection
import com.example.trainreservation.hold.service.HoldCommandService
import com.example.trainreservation.hold.service.HoldQueryService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

@RestController
class HoldController(private val commands: HoldCommandService, private val queries: HoldQueryService) {

    // 경로는 열차 아래에 있지만 업무는 선점 생성이라 이 컨트롤러가 받는다.
    @PostMapping("/trains/{id}/holds")
    fun createHold(
        @PathVariable id: Long,
        @RequestHeader(USER_ID_HEADER, required = false) userId: String?,
        @RequestHeader(REQUEST_KEY_HEADER, required = false) requestKey: String?,
        @RequestBody request: CreateHoldRequest,
    ): ResponseEntity<Any> = withHeaders(userId, requestKey, needsRequestKey = true) { user, key ->
        val command = request.toCommand(user, id, key!!)
            ?: return@withHeaders HoldCreation.Rejected(HoldRejection.INVALID_SEATS).toResponseEntity()
        commands.createHold(command).toResponseEntity()
    }

    @GetMapping("/holds/{id}")
    fun getHold(
        @PathVariable id: Long,
        @RequestHeader(USER_ID_HEADER, required = false) userId: String?,
    ): ResponseEntity<Any> = withHeaders(userId, null, needsRequestKey = false) { user, _ ->
        queries.getHold(user, id).toResponseEntity()
    }

    @PostMapping("/holds/{id}/cancel")
    fun cancelHold(
        @PathVariable id: Long,
        @RequestHeader(USER_ID_HEADER, required = false) userId: String?,
    ): ResponseEntity<Any> = withHeaders(userId, null, needsRequestKey = false) { user, _ ->
        commands.cancelHold(user, id).toResponseEntity()
    }
}
