package com.example.trainreservation

import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile

// ADR 0001의 초기 데이터. 스키마 마이그레이션과 분리해 local 프로필(bootTestRun)에서만 넣는다.
// 테스트 DB에는 넣지 않는다. train 테이블에 노선 이름 열이 없어 이름은 로그로만 남긴다.
@Configuration(proxyBeanMethods = false)
@Profile("local")
class LocalSeedData {

	private val log = LoggerFactory.getLogger(javaClass)

	@Bean
	fun seedTrains(trains: TrainRepository) = ApplicationRunner {
		if (trains.count() > 0) return@ApplicationRunner
		val gyeongbu = trains.save(Train(totalSeats = 100, availableSeats = 100, unitPrice = 59_800))
		val honam = trains.save(Train(totalSeats = 100, availableSeats = 100, unitPrice = 52_900))
		log.info("초기 열차: 경부선 id={}, 호남선 id={}", gyeongbu.id, honam.id)
	}
}
