package com.example.trainreservation.payment.contract

import com.example.trainreservation.config.HttpPaymentGatewayProperties
import com.example.trainreservation.payment.gateway.HttpPaymentGateway
import com.example.trainreservation.payment.gateway.PgResponse
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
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

// 명세 11절 "HTTP 구현의 응답 해석" 가운데 연결 실패, 타임아웃, 해석하지 못한 본문(작업 규칙 6절). 모의 PG 없이 HTTP 구현을 직접 만들어 부른다.
class HttpPaymentGatewayTest {

    @Test
    fun `11절 HTTP 구현의 응답 해석 - 연결할 수 없는 주소로 호출하면 예외 없이 응답 없음을 돌려준다`() {
        // 열었다가 닫은 포트라 연결이 거부된다.
        val closedPort = ServerSocket(0).use { it.localPort }
        val gateway = gateway(URI("http://127.0.0.1:$closedPort"), callTimeout = Duration.ofSeconds(60))

        assertEquals(PgResponse.NoResponse, gateway.pay(1L, "pg-" + UUID.randomUUID(), 100_000))
    }

    @Test
    fun `1절 PG 호출 타임아웃, 11절 - 헤더가 늦거나 본문이 조금씩 와도 호출 타임아웃이 지나면 예외 없이 응답 없음을 돌려준다`() {
        // 두 경우 모두 기다리면 승인 본문이 끝까지 온다. 타임아웃이 응답 전체가 아니라 데이터 사이 간격만 재면 승인을 받는다.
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

            val lateHeaders = assertTimeout(Duration.ofSeconds(2)) {
                gateway(URI("$base/late-headers"), callTimeout).pay(1L, "pg-" + UUID.randomUUID(), 100_000)
            }
            val slowBody = assertTimeout(Duration.ofSeconds(2)) {
                gateway(URI("$base/slow-body"), callTimeout).pay(2L, "pg-" + UUID.randomUUID(), 100_000)
            }

            assertEquals(PgResponse.NoResponse, lateHeaders)
            assertEquals(PgResponse.NoResponse, slowBody)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun `11절 HTTP 구현의 응답 해석 - 200인데 본문을 해석하지 못하거나 result가 네 값이 아니면 예외 없이 응답 없음을 돌려준다`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/not-json/payments") { exchange -> respondOk(exchange, "not json") }
        server.createContext("/unknown-result/payments") { exchange ->
            respondOk(exchange, """{"result":"REFUNDED"}""")
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val callTimeout = Duration.ofSeconds(5)

            // 한 경우가 실패하거나 예외를 던져도 다른 경우의 결과까지 보이도록 둘을 함께 단언한다.
            assertAll(
                {
                    assertEquals(
                        PgResponse.NoResponse,
                        gateway(URI("$base/not-json"), callTimeout).pay(1L, "pg-" + UUID.randomUUID(), 100_000),
                        "JSON이 아닌 본문",
                    )
                },
                {
                    assertEquals(
                        PgResponse.NoResponse,
                        gateway(URI("$base/unknown-result"), callTimeout).pay(
                            2L,
                            "pg-" + UUID.randomUUID(),
                            100_000,
                        ),
                        "result가 네 값이 아닌 본문",
                    )
                },
            )
        } finally {
            server.stop(0)
        }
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

    private fun respondOk(exchange: HttpExchange, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.write(bytes)
        exchange.close()
    }

    private companion object {
        val APPROVED_BODY = """{"result":"APPROVED"}""".toByteArray()
    }
}
