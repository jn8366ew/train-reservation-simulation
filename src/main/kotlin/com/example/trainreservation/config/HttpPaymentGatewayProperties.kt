package com.example.trainreservation.config

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI
import java.time.Duration

// 명세 13절의 PG 연결 타임아웃과 PG 호출 타임아웃, 그리고 모의 PG의 주소다.
// HTTP 구현을 고를 때만 만든다. 가짜 구현을 쓸 때는 주소가 없어도 시작해야 하기 때문이다.
@ConfigurationProperties("payment.http")
@ConditionalOnProperty(name = ["payment.gateway"], havingValue = "http")
data class HttpPaymentGatewayProperties(val baseUrl: URI, val connectTimeout: Duration, val callTimeout: Duration)
