package com.example.trainreservation.payment.gateway

import com.example.trainreservation.config.HttpPaymentGatewayProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.asDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture
import kotlin.time.toKotlinDuration

// 명세 11절: 별도 프로세스 모의 PG의 결제 API를 HTTP로 부른다(ADR 0006). 실패는 예외로 내보내지 않고 응답 없음으로 돌려준다.
// 결제 시작의 coroutine 경로(ADR 0012)가 쓰는 suspend 호출도 같은 HttpClient와 같은 응답 해석으로 제공한다.
@Component
@ConditionalOnProperty(name = ["payment.gateway"], havingValue = "http")
class HttpPaymentGateway(properties: HttpPaymentGatewayProperties, private val jsonMapper: JsonMapper) :
    PaymentGateway,
    SuspendingPaymentGateway {

    private val httpClient = HttpClient.newBuilder()
        // 기본값은 HTTP/2 업그레이드를 시도한다. 모의 PG가 받지 않는 것을 시도하지 않게 1.1로 고정한다.
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(properties.connectTimeout)
        .build()

    private val callTimeout = properties.callTimeout

    private val paymentsUri = URI.create(properties.baseUrl.toString().trimEnd('/') + "/payments")

    // 요청 방식을 JDK HttpClient 기반으로 명시한다. 이 방식의 읽기 타임아웃은 보낸 뒤부터 본문을 다 읽을 때까지 전체를 잰다.
    // 명세 1절의 PG 호출 타임아웃(호출 한 번의 응답을 기다리는 최대 시간)이 그 뜻이다.
    // HttpURLConnection 기반 방식의 읽기 타임아웃은 데이터 사이 간격만 재므로 쓰지 않는다. Spring 버전을 바꾸면 이 동작을 다시 확인한다.
    private val restClient = RestClient.builder()
        .baseUrl(properties.baseUrl.toString())
        .requestFactory(JdkClientHttpRequestFactory(httpClient).apply { setReadTimeout(properties.callTimeout) })
        .build()

    override fun pay(attemptId: Long, idempotencyKey: String, amount: Long): PgResponse {
        val received = try {
            restClient.post()
                .uri("/payments")
                .contentType(MediaType.APPLICATION_JSON)
                .body(requestBody(attemptId, idempotencyKey, amount))
                // 본문을 끝까지 읽은 뒤에 해석한다. 읽는 도중의 실패(타임아웃)와 해석하지 못한 본문을 가르기 위해서다.
                .exchange { _, response ->
                    Received(response.statusCode.value(), response.body.readAllBytes().decodeToString())
                }
        } catch (e: ResourceAccessException) {
            // 명세 11절: 연결 실패와 타임아웃은 가짜 구현의 응답 없음과 같게 다루고 오류 로그를 남기지 않는다.
            return PgResponse.NoResponse
        }
        return interpret(received.status, received.body, attemptId)
    }

    // ADR 0012: 스레드를 붙잡지 않고 future의 완료를 기다린다.
    override suspend fun payAwait(attemptId: Long, idempotencyKey: String, amount: Long): PgResponse {
        val request = HttpRequest.newBuilder(paymentsUri)
            .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
            .POST(HttpRequest.BodyPublishers.ofString(requestBody(attemptId, idempotencyKey, amount)))
            .build()
        // ofString의 future는 본문을 끝까지 읽은 뒤에 완료된다. 보내기(sendAsync)도 제한 시간 블록 안에서 부르므로 연결과 본문까지 PG 호출 타임아웃에 든다.
        // JDK의 HttpRequest.timeout은 본문을 덮지 않아 쓰지 않는다(JDK-8208693).
        // 본문은 동기 경로(decodeToString)와 같게 UTF-8로 읽는다. 응답 헤더의 문자셋에 따라 해석이 갈리지 않게 하기 위해서다.
        // 원래 future의 참조는 블록 밖에 둔다. 시간 초과와 바깥 취소 때 교환 취소를 시도하는 데 쓴다.
        var future: CompletableFuture<HttpResponse<String>>? = null
        val response = try {
            withTimeoutOrNull(callTimeout.toKotlinDuration()) {
                val sent = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
                future = sent
                // await()는 취소될 때 원래 future에 cancel(false)를 먼저 불러 뒤의 cancel(true)가 교환에 닿지 않는다.
                // 그래서 asDeferred().await()로 기다린다.
                sent.asDeferred().await()
            }
        } catch (e: CancellationException) {
            // 바깥 요청의 취소는 삼키지 않고 전파한다. 교환 취소는 시도까지이고, PG가 이미 받은 요청과 승인 효과는 그대로일 수 있다.
            future?.cancel(true)
            throw e
        } catch (e: IOException) {
            // 명세 11절: 연결 실패와 타임아웃은 응답 없음이고 오류 로그를 남기지 않는다.
            return PgResponse.NoResponse
        }
        if (response == null) {
            // 이 호출의 PG 호출 타임아웃. 교환 취소를 시도하고 응답 없음으로 다룬다.
            future?.cancel(true)
            return PgResponse.NoResponse
        }
        return interpret(response.statusCode(), response.body(), attemptId)
    }

    // 명세 11절 "HTTP 구현의 응답 해석" 가운데 응답을 받은 뒤의 부분. 두 호출 경로가 함께 쓴다.
    private fun interpret(status: Int, body: String, attemptId: Long): PgResponse {
        if (status != 200) {
            log.error("모의 PG가 200이 아닌 상태로 응답했다. 응답 없음으로 다룬다. 상태 {}, 결제 시도 {}", status, attemptId)
            return PgResponse.NoResponse
        }
        return when (readResult(body)) {
            "APPROVED" -> PgResponse.Approved

            "DECLINED" -> PgResponse.Declined

            "PROCESSING" -> PgResponse.Processing

            "REQUEST_ERROR" -> PgResponse.RequestError

            else -> {
                log.error("모의 PG의 응답 본문을 해석하지 못했다. 응답 없음으로 다룬다. 상태 {}, 결제 시도 {}", status, attemptId)
                PgResponse.NoResponse
            }
        }
    }

    private fun requestBody(attemptId: Long, idempotencyKey: String, amount: Long): String =
        jsonMapper.writeValueAsString(PaymentRequest(attemptId, idempotencyKey, amount))

    // 명세 11절 HTTP 형식의 결제 응답 {result}. 해석하지 못하면 null이다.
    private fun readResult(body: String): String? = try {
        jsonMapper.readTree(body).get("result")?.takeIf { it.isString }?.stringValue()
    } catch (e: JacksonException) {
        null
    }

    // 명세 11절 HTTP 형식의 결제 요청 본문.
    private data class PaymentRequest(val attemptId: Long, val idempotencyKey: String, val amount: Long)

    private class Received(val status: Int, val body: String)
}

private val log = LoggerFactory.getLogger(HttpPaymentGateway::class.java)
