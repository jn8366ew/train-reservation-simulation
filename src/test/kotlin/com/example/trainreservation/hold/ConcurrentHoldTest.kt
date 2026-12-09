package com.example.trainreservation.hold

import com.example.trainreservation.support.InvariantCheck
import com.example.trainreservation.support.runConcurrently
import com.example.trainreservation.train.Train
import com.example.trainreservation.train.TrainRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.RepeatedTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

// 설정값(좌석 수, 요청 수, 반복 수)은 실험 2 문서 3~4절의 값이다.
// 판정은 DB에 남은 값과 공용 검사로 한다. 같은 요청 키 상황만 "모든 응답이 같은 선점"을 위해 응답을 본다.
// 반복마다 전용 열차와 사용자 ID를 새로 만든다. 테스트 메서드의 트랜잭션 롤백에 의존하지 않는다.
// 생성 방식이 조건부 UPDATE 하나만 남았지만 하위 클래스 구조는 그대로 둔다. 구조는 13-4a에서 좌석 방식으로 옮길 때 정한다(13-2).
abstract class ConcurrentHoldTest {

	@Autowired
	lateinit var service: HoldService

	@Autowired
	lateinit var trains: TrainRepository

	@Autowired
	lateinit var jdbc: JdbcTemplate

	@Autowired
	lateinit var invariants: InvariantCheck

	@AfterEach
	fun checkInvariants() = invariants.assertAll()

	@RepeatedTest(20)
	fun `12절 초과 판매, I1 - 남은 수량보다 많은 선점 요청이 동시에 와도 초과 판매가 없다`() {
		val train = newTrain(totalSeats = 10)

		val results = runConcurrently((1..50).map { i ->
			{ service.create("user-" + UUID.randomUUID(), train.id!!, seats = 3, requestKey = "key-$i") }
		})

		val summary = summarize(results)
		assertNoExceptions(results, summary)
		assertEquals(3, count("select count(*) from hold where train_id = ? and status = 'ACTIVE'", train.id!!), summary)
		assertEquals(1, availableSeats(train), summary)
	}

	@RepeatedTest(20)
	fun `12절 같은 사용자의 동시 선점, I2 - 한 사용자의 동시 선점이 한도를 넘지 않는다`() {
		val train = newTrain(totalSeats = 100)
		val user = "user-" + UUID.randomUUID()

		val results = runConcurrently((1..8).map { i ->
			{ service.create(user, train.id!!, seats = 2, requestKey = "key-$i") }
		})

		val summary = summarize(results)
		assertNoExceptions(results, summary)
		assertEquals(
			2,
			count("select count(*) from hold where train_id = ? and user_id = ? and status = 'ACTIVE'", train.id!!, user),
			summary,
		)
		assertEquals(96, availableSeats(train), summary)
	}

	@RepeatedTest(20)
	fun `12절 같은 요청 키의 동시 요청, 5절, I9 - 선점은 한 건이고 모든 응답이 같은 선점을 돌려준다`() {
		val train = newTrain(totalSeats = 100)
		val user = "user-" + UUID.randomUUID()

		val results = runConcurrently((1..8).map {
			{ service.create(user, train.id!!, seats = 3, requestKey = "key-1") }
		})

		val summary = summarize(results)
		assertEquals(1, count("select count(*) from hold where user_id = ? and request_key = ?", user, "key-1"), summary)
		assertEquals(97, availableSeats(train), summary)
		val holdIds = results.map { result ->
			when (val creation = result.getOrNull()) {
				is HoldCreation.Created -> creation.hold.id
				is HoldCreation.Existing -> creation.hold.id
				is HoldCreation.Rejected, null -> null
			}
		}
		assertTrue(holdIds.none { it == null } && holdIds.toSet().size == 1, "모든 응답이 같은 선점이어야 한다: $summary")
		assertNoExceptions(results, summary)
	}

	// 설정값은 실험 2 문서 3절의 "선점 생성과 선점 취소" 행이다. 생성 수는 실행 순서에 따라 달라지므로 단언하지 않는다.
	// 이 테스트의 통과를 "생성과 취소의 경합을 확인했다"로 적지 않는다. 실제로 겹쳤는지는 확인하지 않는다.
	// 겹치는 경로는 순서를 통제한 테스트(CancelLockWaitTest 등)가 맡는다.
	@RepeatedTest(20)
	fun `12절 선점 생성과 선점 취소, I1 - 같은 열차에서 생성과 취소가 동시에 일어나도 수량이 보존된다`() {
		val train = newTrain(totalSeats = 10)
		val owners = (1..6).map { "user-" + UUID.randomUUID() }
		val existing = owners.map { owner ->
			val created = service.create(owner, train.id!!, seats = 1, requestKey = "key-1")
			owner to assertIs<HoldCreation.Created>(created).hold.id!!
		}
		val initialAvailable = availableSeats(train)
		assertEquals(4, initialAvailable)
		val newUsers = (1..8).map { "user-" + UUID.randomUUID() }

		val cancels = existing.map { (owner, holdId) -> { service.cancel(owner, holdId) as Any } }
		val creates = newUsers.map { newUser -> { service.create(newUser, train.id!!, seats = 1, requestKey = "key-1") as Any } }
		val results = runConcurrently(cancels + creates)

		val summary = results.map { it.fold(onSuccess = { r -> r::class.simpleName }, onFailure = { e -> e::class.simpleName }) }
			.groupingBy { it }.eachCount().toString()
		val failures = results.mapNotNull { it.exceptionOrNull() }
		assertTrue(failures.isEmpty(), "워커 스레드 예외 ${failures.size}건: $summary\n첫 예외: ${failures.firstOrNull()}")
		results.take(cancels.size).forEach { assertIs<HoldCancellation.Cancelled>(it.getOrThrow(), summary) }

		val returned = count(
			"select coalesce(sum(seats), 0) from hold where train_id = ? and status = 'CANCELLED'",
			train.id!!,
		)
		val newlyHeld = count(
			"select coalesce(sum(seats), 0) from hold where train_id = ? and status = 'ACTIVE' and user_id in (${newUsers.joinToString { "?" }})",
			train.id!!, *newUsers.toTypedArray(),
		)
		val available = availableSeats(train)
		assertEquals(initialAvailable + returned - newlyHeld, available, summary)
		assertTrue(available >= 0, "판매 가능 수량이 음수다: $available, $summary")
	}

	// `v1-quantity`에서 다른 생성 방식의 하위 클래스가 재정의하던 자리다(ADR 0010 T14). 구조는 13-4a에서 정한다.
	protected open fun newTrain(totalSeats: Int): Train =
		trains.save(Train(totalSeats = totalSeats, availableSeats = totalSeats, unitPrice = 50_000))

	protected open fun availableSeats(train: Train): Int = trains.findById(train.id!!).orElseThrow().availableSeats

	private fun count(sql: String, vararg args: Any): Int = jdbc.queryForObject(sql, Int::class.java, *args)!!

	private fun assertNoExceptions(results: List<Result<HoldCreation>>, summary: String) {
		val failures = results.mapNotNull { it.exceptionOrNull() }
		assertTrue(failures.isEmpty(), "워커 스레드 예외 ${failures.size}건: $summary\n첫 예외: ${failures.firstOrNull()}")
	}

	// 실패 모양을 실험 문서 6절에 기록하려고 결과 종류별 건수를 단언 메시지에 싣는다.
	private fun summarize(results: List<Result<HoldCreation>>): String =
		results.groupingBy { result ->
			result.fold(
				onSuccess = { creation ->
					when (creation) {
						is HoldCreation.Created -> "Created"
						is HoldCreation.Existing -> "Existing"
						is HoldCreation.Rejected -> "Rejected(${creation.reason})"
					}
				},
				onFailure = { it::class.simpleName ?: "Exception" },
			)
		}.eachCount().toString()
}
