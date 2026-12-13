package com.example.trainreservation.hold.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

@Entity
@Table(name = "hold")
class Hold(
    val trainId: Long,
    val userId: String,
    val seats: Int,
    // 명세 2절: 결제 금액은 선점을 만들 때 저장하고 이후 바뀌지 않는다. updatable = false는 expiresAt과 같은 이유다.
    @Column(updatable = false)
    val amount: Long,
    @Enumerated(EnumType.STRING)
    var status: HoldStatus,
    // 명세 I3: 만료 시각은 만든 뒤 바뀌지 않는다. val은 코드의 대입을, updatable = false는 UPDATE 문에 실리는 것을 막는다.
    @Column(updatable = false)
    val expiresAt: Instant,
    val requestKey: String,
    var currentAttemptId: Long? = null,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
}
