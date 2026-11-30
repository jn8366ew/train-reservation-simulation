package com.example.trainreservation

import org.springframework.boot.fromApplication
import org.springframework.boot.with


fun main(args: Array<String>) {
	fromApplication<TrainReservationSpringApplication>()
		.with(TestcontainersConfiguration::class, LocalSeedData::class)
		.withAdditionalProfiles("local")
		.run(*args)
}
