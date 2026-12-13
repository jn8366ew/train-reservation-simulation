package com.example.trainreservation

import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.container.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import kotlin.test.assertEquals

// 명세 8절 격리 수준(작업 규칙 6절 예외 3): 코드와 설정에서 격리 수준을 정하지 않고 DB 기본값에 기댄다.
// 그 전제가 바뀌면 이 테스트가 알린다. 애플리케이션의 트랜잭션 관리자로 연 트랜잭션 안에서 읽는다.
@Import(TestcontainersConfiguration::class, TestClockConfiguration::class)
@SpringBootTest
class IsolationLevelTest {

    @Autowired
    lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    lateinit var jdbc: JdbcTemplate

    @Test
    fun `명세 8절 격리 수준 - 애플리케이션의 트랜잭션은 READ COMMITTED다`() {
        val isolation = TransactionTemplate(transactionManager).execute {
            jdbc.queryForObject("select current_setting('transaction_isolation')", String::class.java)
        }

        assertEquals("read committed", isolation)
    }
}
