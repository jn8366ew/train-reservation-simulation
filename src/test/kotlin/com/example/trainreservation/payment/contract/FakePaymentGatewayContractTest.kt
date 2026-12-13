package com.example.trainreservation.payment.contract

import com.example.trainreservation.payment.gateway.FakePaymentGateway
import com.example.trainreservation.payment.gateway.PaymentGateway
import com.example.trainreservation.support.container.TestcontainersConfiguration
import com.example.trainreservation.support.fixture.FakePgTestControl
import com.example.trainreservation.support.fixture.PgTestControl
import com.example.trainreservation.support.invariant.InvariantCheck
import org.junit.jupiter.api.AfterEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

// 공통 계약 테스트를 가짜 구현에 돌리고(명세 11절), 끝에 불변 조건 공용 검사를 실행한다.
@Import(TestcontainersConfiguration::class, InvariantCheck::class)
@SpringBootTest
class FakePaymentGatewayContractTest : PaymentGatewayContractTest() {

    @Autowired
    lateinit var fake: FakePaymentGateway

    @Autowired
    lateinit var invariants: InvariantCheck

    override val gateway: PaymentGateway get() = fake

    override val control: PgTestControl get() = FakePgTestControl(fake)

    @AfterEach
    fun checkInvariants() {
        invariants.assertAll()
    }
}
