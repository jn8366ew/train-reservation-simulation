package com.example.trainreservation.payment.contract

import com.example.trainreservation.config.HttpPaymentGatewayProperties
import com.example.trainreservation.payment.gateway.HttpPaymentGateway
import com.example.trainreservation.payment.gateway.PaymentGateway
import com.example.trainreservation.support.container.MockPgContainersConfiguration
import com.example.trainreservation.support.fixture.HttpPgTestControl
import com.example.trainreservation.support.fixture.PgTestControl
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import tools.jackson.databind.json.JsonMapper

// 공통 계약 테스트를 HTTP 구현에 돌린다(명세 11절, ADR 0006). 모의 PG는 별도 프로세스로 컨테이너에서 띄운다.
// 이 테스트는 예매 서버의 테이블을 건드리지 않으므로 공용 검사를 실행하지 않는다(작업 규칙 6절).
// 구현을 고르는 조건이 컨테이너 주소를 넣는 시점보다 먼저 판정될 수 있어서, payment.gateway는 정적 속성으로 준다.
@Import(MockPgContainersConfiguration::class)
@SpringBootTest(properties = ["payment.gateway=http"])
class HttpPaymentGatewayContractTest : PaymentGatewayContractTest() {

    // 구현 타입으로 받는다. 가짜 구현이 골라지면 주입이 실패해 바로 드러난다.
    @Autowired
    lateinit var http: HttpPaymentGateway

    @Autowired
    lateinit var properties: HttpPaymentGatewayProperties

    @Autowired
    lateinit var jsonMapper: JsonMapper

    override val gateway: PaymentGateway get() = http

    // 제어용 API를 부르는 클라이언트를 테스트 하나에서 한 번만 만든다. 주입이 끝난 뒤 처음 쓸 때 만들어야 해서 lazy로 둔다.
    override val control: PgTestControl by lazy { HttpPgTestControl(properties.baseUrl, jsonMapper) }
}
