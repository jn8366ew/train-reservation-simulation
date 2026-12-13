package com.example.trainreservation.payment.contract

import com.example.trainreservation.config.HttpPaymentGatewayProperties
import com.example.trainreservation.payment.gateway.HttpPaymentGateway
import com.example.trainreservation.payment.gateway.PgResponse
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.junit.jupiter.api.assertTimeout
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.test.assertEquals

// 명세 11절 "HTTP 구현의 응답 해석" 가운데 연결 실패와 타임아웃을 coroutine 경로의 PG 호출(ADR 0012)에도 확인한다(작업 규칙 6절).
// 이 테스트는 클라이언트가 정해진 시간 안에 응답 없음을 돌려주는지만 본다. PG 쪽 연결이 닫혔다는 증거로 쓰지 않는다.
class HttpPaymentGatewayAwaitTest {

    @Test
    fun `1절 PG 호출 타임아웃, 11절 연결 실패와 타임아웃(coroutine 경로) - 연결할 수 없는 주소, 늦은 헤더, 조금씩 오는 본문에 정해진 시간 안에 예외 없이 응답 없음을 돌려준다`() {
        // 열었다가 닫은 포트라 연결이 거부된다.
        val closedPort = ServerSocket(0).use { it.localPort }
        // 두 경우 모두 기다리면 승인 본문이 끝까지 온다. 타임아웃이 응답 전체를 재지 않으면 승인을 받는다.
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/late-headers/payments") { exchange ->
            respondQuietly(exchange) {
                Thread.sleep(3_000)
                exchange.sendResponseHeaders(200, APPROVED_BODY.size.toLong())
                exchange.responseBody.write(APPROVED_BODY)
            }
        }
        server.createContext("/slow-body/payments") { exchange ->
            respondQuietly(exchange) {
                exchange.sendResponseHeaders(200, APPROVED_BODY.size.toLong())
                for (byte in APPROVED_BODY) {
                    exchange.responseBody.write(byte.toInt())
                    exchange.responseBody.flush()
                    Thread.sleep(150)
                }
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val callTimeout = Duration.ofSeconds(1)

            // 한 경우가 실패하거나 예외를 던져도 다른 경우의 결과까지 보이도록 셋을 함께 단언한다.
            assertAll(
                {
                    assertEquals(
                        PgResponse.NoResponse,
                        payWithin(URI("http://127.0.0.1:$closedPort"), callTimeout, 1L),
                        "연결할 수 없는 주소",
                    )
                },
                { assertEquals(PgResponse.NoResponse, payWithin(URI("$base/late-headers"), callTimeout, 2L), "늦은 헤더") },
                {
                    assertEquals(PgResponse.NoResponse, payWithin(URI("$base/slow-body"), callTimeout, 3L), "조금씩 오는 본문")
                },
            )
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    // 호출 타임아웃(1초)에 여유를 더한 2초 안에 끝나야 한다.
    private fun payWithin(baseUrl: URI, callTimeout: Duration, attemptId: Long): PgResponse =
        assertTimeout(Duration.ofSeconds(2)) {
            runBlocking { gateway(baseUrl, callTimeout).payAwait(attemptId, "pg-" + UUID.randomUUID(), 100_000) }
        }

    private fun gateway(baseUrl: URI, callTimeout: Duration) = HttpPaymentGateway(
        HttpPaymentGatewayProperties(baseUrl, connectTimeout = Duration.ofSeconds(5), callTimeout = callTimeout),
        JsonMapper.builder().build(),
    )

    // 클라이언트가 타임아웃으로 먼저 끊으면 서버 쪽 쓰기가 실패한다. 확인하려는 것은 클라이언트이므로 무시한다.
    private fun respondQuietly(exchange: HttpExchange, respond: () -> Unit) {
        try {
            respond()
        } catch (ignored: IOException) {
        } catch (ignored: InterruptedException) {
        } finally {
            exchange.close()
        }
    }

    private companion object {
        val APPROVED_BODY = """{"result":"APPROVED"}""".toByteArray()
    }
}
