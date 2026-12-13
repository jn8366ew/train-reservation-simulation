package com.example.trainreservation.train.repository

import com.example.trainreservation.train.domain.Train
import org.springframework.data.jpa.repository.JpaRepository

interface TrainRepository : JpaRepository<Train, Long>
