package com.example.trainreservation.support.fixture

import com.example.trainreservation.payment.gateway.FakeFailure
import com.example.trainreservation.payment.gateway.FakeOutcome
import com.example.trainreservation.payment.gateway.FakePaymentGateway
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import java.net.URI

// 명세 11절 결과 지정, 장애 설정, 테스트용 확인 수단. 같은 계약 테스트를 두 구현에 돌리려고 부르는 방법을 하나로 맞춘다(ADR 0006, 0007).
interface PgTestControl {
    fun setOutcome(outcome: FakeOutcome)

    fun setFailure(failure: FakeFailure)

    fun complete(idempotencyKey: String, approved: Boolean)

    fun approvalCount(attemptId: Long): Int

    // 결과 지정과 장애 설정은 전역이고 바꿀 때까지 이어지므로 기본값(승인, 장애 없음)으로 되돌린다.
    fun reset()
}

// 가짜 구현은 테스트가 직접 부른다(명세 11절).
class FakePgTestControl(private val fake: FakePaymentGateway) : PgTestControl {
    override fun setOutcome(outcome: FakeOutcome) {
        fake.nextOutcome = outcome
    }

    override fun setFailure(failure: FakeFailure) {
        fake.failure = failure
    }

    override fun complete(idempotencyKey: String, approved: Boolean) {
        fake.complete(idempotencyKey, approved)
    }

    override fun approvalCount(attemptId: Long): Int = fake.approvalCount(attemptId)

    override fun reset() {
        fake.nextOutcome = FakeOutcome.APPROVE
        fake.failure = FakeFailure.NONE
    }
}

// HTTP 구현은 모의 PG의 제어용 API로 부른다(명세 11절 HTTP 형식). 응답 코드가 명세와 다르면 예외를 던진다.
// 처리 중이 아닌 키를 끝내면 409를 받아 예외가 된다. 가짜 구현이 같은 경우에 예외를 던지는 것과 맞춘다.
class HttpPgTestControl(baseUrl: URI, private val jsonMapper: JsonMapper) : PgTestControl {

    private val restClient = RestClient.create(baseUrl.toString())

    override fun setOutcome(outcome: FakeOutcome) {
        val response = restClient.put()
            .uri("/control/outcome")
            .contentType(MediaType.APPLICATION_JSON)
            // 결과 지정의 값 이름은 가짜 구현의 것과 같다(APPROVE, DECLINE, PROCESSING).
            .body(jsonMapper.writeValueAsString(mapOf("outcome" to outcome.name)))
            .retrieve()
            .toBodilessEntity()
        expectStatus(204, response)
    }

    override fun setFailure(failure: FakeFailure) {
        val response = restClient.put()
            .uri("/control/failure")
            .contentType(MediaType.APPLICATION_JSON)
            // 장애 설정의 값 이름은 가짜 구현의 것과 같다(NONE, UNREACHABLE, RESPONSE_LOST).
            .body(jsonMapper.writeValueAsString(mapOf("failure" to failure.name)))
            .retrieve()
            .toBodilessEntity()
        expectStatus(204, response)
    }

    override fun complete(idempotencyKey: String, approved: Boolean) {
        val response = restClient.post()
            .uri("/control/payments/{idempotencyKey}/complete", idempotencyKey)
            .contentType(MediaType.APPLICATION_JSON)
            .body(jsonMapper.writeValueAsString(mapOf("approved" to approved)))
            .retrieve()
            .toBodilessEntity()
        expectStatus(204, response)
    }

    override fun approvalCount(attemptId: Long): Int {
        val response = restClient.get()
            .uri("/control/attempts/{attemptId}/approval-count", attemptId)
            .retrieve()
            .toEntity(String::class.java)
        expectStatus(200, response)
        return jsonMapper.readTree(response.body).get("count").intValue()
    }

    override fun reset() {
        setOutcome(FakeOutcome.APPROVE)
        setFailure(FakeFailure.NONE)
    }

    // 4xx와 5xx는 RestClient가 먼저 예외로 던진다. 여기서는 2xx 가운데 명세와 다른 코드를 잡는다.
    private fun expectStatus(expected: Int, response: ResponseEntity<*>) {
        check(response.statusCode.value() == expected) { "모의 PG 제어용 API가 ${response.statusCode}로 응답했다. 기대값 $expected" }
    }
}
