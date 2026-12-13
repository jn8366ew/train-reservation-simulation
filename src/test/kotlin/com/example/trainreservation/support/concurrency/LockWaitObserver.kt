package com.example.trainreservation.support.concurrency

import java.sql.Connection
import java.time.Duration
import javax.sql.DataSource
import kotlin.test.fail

// 작업 규칙 6절 "락 대기를 확인하며 순서를 통제": 상대 연결이 테스트의 락을 기다리는지 별도 연결에서 본다.
// 관측 연결은 자동 커밋이다. 문장마다 새 트랜잭션이라 pg_stat_activity를 매번 새로 읽는다(pg_stat_clear_snapshot을 쓰지 않는다).
// 호출 식별은 소거로 한다. 테스트 쪽 연결(락 보유, 관측)이 아니고, 아래 조건을 모두 채우는 연결을 후보로 센다.
// application_name으로 구별하지 않는다(9-1 계획의 승인 반영).
class LockWaitObserver(dataSource: DataSource) : AutoCloseable {

    private val connection: Connection = dataSource.connection.apply { autoCommit = true }

    // phrase: 기다리는 문장에 들어 있어야 하는 구문. 테이블 이름만이 아니라 잠금이나 갱신의 구문까지 넣는다.
    fun candidates(holderPid: Int, phrase: String): Int = candidatePids(holderPid, phrase).size

    private fun candidatePids(holderPid: Int, phrase: String): List<Int> =
        connection.prepareStatement(CANDIDATES).use { statement ->
            statement.setInt(1, holderPid)
            statement.setInt(2, holderPid)
            statement.setString(3, phrase)
            statement.executeQuery().use { rows ->
                buildList { while (rows.next()) add(rows.getInt(1)) }
            }
        }

    // 제한 시간은 타이밍을 맞추는 용도가 아니라 실패를 판정하는 용도다. 그 안에 후보가 정확히 하나가 되지 않으면 실패한다.
    // 쉬지 않고 다시 조회한다(대기 시간을 쓰지 않는다). 조회 한 번의 왕복이 간격이 된다.
    // 찾은 연결의 PID를 돌려준다. 그 연결을 종료하는 테스트(10-1d)가 쓴다.
    fun awaitExactlyOne(holderPid: Int, phrase: String, timeout: Duration): Int {
        val deadline = System.nanoTime() + timeout.toNanos()
        var last = -1
        while (System.nanoTime() < deadline) {
            val pids = candidatePids(holderPid, phrase)
            last = pids.size
            if (last == 1) return pids.single()
            if (last > 1) fail("후보가 ${last}개다. 이 구간에 테스트가 띄운 호출은 하나여야 한다: phrase=$phrase")
        }
        fail("${timeout.toMillis()}ms 안에 후보가 정확히 하나가 되지 않았다(마지막 ${last}개): phrase=$phrase")
    }

    // 명세 12절 장애 표 "COMMIT을 기다리는 연결을 종료". true는 신호를 보냈다는 뜻일 뿐이라 종료는 awaitGone으로 확인한다.
    fun terminate(pid: Int) {
        val signalled = connection.prepareStatement("select pg_terminate_backend(?)").use { statement ->
            statement.setInt(1, pid)
            statement.executeQuery().use { rows ->
                rows.next()
                rows.getBoolean(1)
            }
        }
        if (!signalled) fail("pg_terminate_backend($pid)가 false를 돌려줬다")
    }

    // 그 PID가 pg_stat_activity에서 사라질 때까지 다시 조회한다. 제한 시간은 실패 판정용이다.
    fun awaitGone(pid: Int, timeout: Duration) {
        val deadline = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < deadline) {
            val present = connection.prepareStatement(
                "select count(*) from pg_stat_activity where pid = ?",
            ).use { statement ->
                statement.setInt(1, pid)
                statement.executeQuery().use { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            }
            if (present == 0) return
        }
        fail("${timeout.toMillis()}ms 안에 연결 $pid 가 사라지지 않았다")
    }

    override fun close() = connection.close()

    private companion object {
        val CANDIDATES = """
			select pid from pg_stat_activity
			where datname = current_database()
			  and pid <> pg_backend_pid()
			  and pid <> ?
			  and state = 'active'
			  and wait_event_type = 'Lock'
			  and ? = any(pg_blocking_pids(pid))
			  and position(? in query) > 0
        """.trimIndent()
    }
}

// 락을 쥔 테스트 연결의 PID. 관측 조건의 pg_blocking_pids와 대조한다.
fun backendPid(connection: Connection): Int = connection.createStatement().use { statement ->
    statement.executeQuery("select pg_backend_pid()").use { rows ->
        rows.next()
        rows.getInt(1)
    }
}
