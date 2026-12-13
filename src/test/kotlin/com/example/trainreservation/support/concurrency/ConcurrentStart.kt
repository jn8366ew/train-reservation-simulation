package com.example.trainreservation.support.concurrency

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.fail

private const val TIMEOUT_SECONDS = 60L

// 작업 규칙 6절: 스레드 테스트는 동시 출발 장치를 쓴다. 대기 시간으로 타이밍을 맞추지 않는다.
// 모든 스레드가 준비된 뒤 한 번에 출발시키고, 각 작업의 결과를 성공값이나 예외로 모아 돌려준다.
// 예외를 삼키지 않고 돌려주는 이유: 테스트가 "예외 0건"을 확인해야 워커 스레드의 예외가 조용히 사라지지 않는다.
fun <T> runConcurrently(tasks: List<() -> T>): List<Result<T>> {
    val ready = CountDownLatch(tasks.size)
    val start = CountDownLatch(1)
    val pool = Executors.newFixedThreadPool(tasks.size)
    try {
        val futures = tasks.map { task ->
            pool.submit<Result<T>> {
                ready.countDown()
                start.await()
                runCatching(task)
            }
        }
        if (!ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) fail("스레드 ${tasks.size}개가 ${TIMEOUT_SECONDS}초 안에 준비되지 않았다")
        start.countDown()

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        return futures.map { future ->
            try {
                future.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
            } catch (e: TimeoutException) {
                fail("출발 뒤 ${TIMEOUT_SECONDS}초 안에 끝나지 않았다", e)
            }
        }
    } finally {
        pool.shutdownNow()
    }
}
