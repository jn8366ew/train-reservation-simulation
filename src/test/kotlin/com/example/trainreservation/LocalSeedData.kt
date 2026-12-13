package com.example.trainreservation

import com.example.trainreservation.support.fixture.ALL_SEAT_NUMBERS
import com.example.trainreservation.support.fixture.saveTrainWithSeats
import com.example.trainreservation.train.repository.TrainRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

// ADR 0001의 초기 데이터. 스키마 마이그레이션과 분리해 local 프로필(bootTestRun)에서만 넣는다.
// 테스트 DB에는 넣지 않는다. train 테이블에 노선 이름 열이 없어 이름은 로그로만 남긴다.
// 열차마다 좌석 1,000석(명세 12절). 두 열차 모두 일반석 30,000원, 특등석 50,000원이다(명세 13절).
@Configuration(proxyBeanMethods = false)
@Profile("local")
class LocalSeedData {

    private val log = LoggerFactory.getLogger(javaClass)

    // 두 열차와 좌석 2,000행을 한 트랜잭션으로 커밋한다. 도중에 실패하면 좌석 없는 열차가 남아,
    // 다음 실행이 "열차가 이미 있다"며 시드를 건너뛰기 때문이다. 저장소의 save와 JdbcTemplate은 이 트랜잭션에 참여한다.
    @Bean
    fun seedTrains(trains: TrainRepository, jdbc: JdbcTemplate, transactionManager: PlatformTransactionManager) =
        ApplicationRunner {
            TransactionTemplate(transactionManager).executeWithoutResult {
                if (trains.count() > 0) return@executeWithoutResult
                val gyeongbu =
                    saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS, unitPrice = 30_000, firstClassUnitPrice = 50_000)
                val honam =
                    saveTrainWithSeats(trains, jdbc, ALL_SEAT_NUMBERS, unitPrice = 30_000, firstClassUnitPrice = 50_000)
                log.info("초기 열차: 경부선 id={}, 호남선 id={}", gyeongbu.id, honam.id)
            }
        }
}
