package com.example.trainreservation.payment

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration

// 명세 13절의 PG 연결 타임아웃과 PG 호출 타임아웃, 그리고 모의 PG의 주소다.
// HTTP 구현을 고를 때만 만든다. 가짜 구현을 쓸 때는 주소가 없어도 시작해야 하기 때문이다.
@ConfigurationProperties("payment.http")
@ConditionalOnProperty(name = ["payment.gateway"], havingValue = "http")
data class HttpPaymentGatewayProperties(
	val baseUrl: URI,
	val connectTimeout: Duration,
	val callTimeout: Duration,
)

// 명세 11절: 별도 프로세스 모의 PG의 결제 API를 HTTP로 부른다(ADR 0006). 실패는 예외로 내보내지 않고 응답 없음으로 돌려준다.
@Component
@ConditionalOnProperty(name = ["payment.gateway"], havingValue = "http")
class HttpPaymentGateway(
	properties: HttpPaymentGatewayProperties,
	private val jsonMapper: JsonMapper,
) : PaymentGateway {

	// 요청 방식을 JDK HttpClient 기반으로 명시한다. 이 방식의 읽기 타임아웃은 보낸 뒤부터 본문을 다 읽을 때까지 전체를 잰다.
	// 명세 1절의 PG 호출 타임아웃(호출 한 번의 응답을 기다리는 최대 시간)이 그 뜻이다.
	// HttpURLConnection 기반 방식의 읽기 타임아웃은 데이터 사이 간격만 재므로 쓰지 않는다. Spring 버전을 바꾸면 이 동작을 다시 확인한다.
	private val restClient = RestClient.builder()
		.baseUrl(properties.baseUrl.toString())
		.requestFactory(
			JdkClientHttpRequestFactory(
				HttpClient.newBuilder()
					// 기본값은 HTTP/2 업그레이드를 시도한다. 모의 PG가 받지 않는 것을 시도하지 않게 1.1로 고정한다.
					.version(HttpClient.Version.HTTP_1_1)
					.connectTimeout(properties.connectTimeout)
					.build(),
			).apply { setReadTimeout(properties.callTimeout) },
		)
		.build()

	override fun pay(attemptId: Long, idempotencyKey: String, amount: Long): PgResponse {
		val received = try {
			restClient.post()
				.uri("/payments")
				.contentType(MediaType.APPLICATION_JSON)
				.body(jsonMapper.writeValueAsString(PaymentRequest(attemptId, idempotencyKey, amount)))
				// 본문을 끝까지 읽은 뒤에 해석한다. 읽는 도중의 실패(타임아웃)와 해석하지 못한 본문을 가르기 위해서다.
				.exchange { _, response -> Received(response.statusCode.value(), response.body.readAllBytes().decodeToString()) }
		} catch (e: ResourceAccessException) {
			// 명세 11절: 연결 실패와 타임아웃은 가짜 구현의 응답 없음과 같게 다루고 오류 로그를 남기지 않는다.
			return PgResponse.NoResponse
		}
		if (received.status != 200) {
			log.error("모의 PG가 200이 아닌 상태로 응답했다. 응답 없음으로 다룬다. 상태 {}, 결제 시도 {}", received.status, attemptId)
			return PgResponse.NoResponse
		}
		return when (readResult(received.body)) {
			"APPROVED" -> PgResponse.Approved
			"DECLINED" -> PgResponse.Declined
			"PROCESSING" -> PgResponse.Processing
			"REQUEST_ERROR" -> PgResponse.RequestError
			else -> {
				log.error("모의 PG의 응답 본문을 해석하지 못했다. 응답 없음으로 다룬다. 상태 {}, 결제 시도 {}", received.status, attemptId)
				PgResponse.NoResponse
			}
		}
	}

	// 명세 11절 HTTP 형식의 결제 응답 {result}. 해석하지 못하면 null이다.
	private fun readResult(body: String): String? =
		try {
			jsonMapper.readTree(body).get("result")?.takeIf { it.isString }?.stringValue()
		} catch (e: JacksonException) {
			null
		}

	// 명세 11절 HTTP 형식의 결제 요청 본문.
	private data class PaymentRequest(val attemptId: Long, val idempotencyKey: String, val amount: Long)

	private class Received(val status: Int, val body: String)
}

private val log = LoggerFactory.getLogger(HttpPaymentGateway::class.java)
