package com.example.trainreservation.support.fixture

import com.example.trainreservation.train.domain.SeatGrade
import com.example.trainreservation.train.domain.Train
import com.example.trainreservation.train.repository.TrainRepository
import org.springframework.jdbc.core.JdbcTemplate

// 1,000석 열차의 좌석 번호(A1~A50, ..., T1~T50). 시드와 시드 좌석 구성 테스트가 같은 목록을 쓴다.
val ALL_SEAT_NUMBERS: List<String> = ('A'..'T').flatMap { car -> (1..50).map { no -> "$car$no" } }

// 좌석 번호 목록으로 열차와 좌석을 함께 만든다. 기본 구성을 두지 않는다. 사례마다 필요한 좌석이 테스트에 드러나게 한다(계획 4절).
// 두 등급의 단가도 기본값 없이 받는다. 사례의 단가가 테스트에 드러나 기대값을 그 값에서 계산할 수 있게 한다(13-6 작업 지시 4절 3).
// 좌석이 필요한 테스트는 Train(...)을 직접 부르지 않고 이 함수를 쓴다. 열차 행과 좌석 행의 구성을 한 곳에서 맞춘다.
// 트랜잭션을 열지 않는다. 열차와 좌석을 한 트랜잭션으로 넣어야 하는 호출자(LocalSeedData)는 바깥에서 연다.
fun saveTrainWithSeats(
    trains: TrainRepository,
    jdbc: JdbcTemplate,
    seatNumbers: List<String>,
    unitPrice: Long,
    firstClassUnitPrice: Long,
): Train {
    val train = trains.save(
        Train(totalSeats = seatNumbers.size, unitPrice = unitPrice, firstClassUnitPrice = firstClassUnitPrice),
    )
    val rows = seatNumbers.map { number ->
        val car = number.substring(0, 1)
        arrayOf<Any>(train.id!!, car, number.substring(1).toInt(), gradeOf(car).name)
    }
    jdbc.batchUpdate("insert into seat (train_id, car, no, grade) values (?, ?, ?, ?)", rows)
    return train
}

// 명세 1절: A~E호차는 특등, F~T호차는 일반이다. 틀리면 V3의 CHECK가 삽입을 거절한다.
private fun gradeOf(car: String): SeatGrade = if (car[0] in 'A'..'E') SeatGrade.FIRST else SeatGrade.STANDARD
