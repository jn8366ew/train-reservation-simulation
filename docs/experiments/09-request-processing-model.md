# 실험 9. PG 응답을 기다리는 동안 요청을 맡은 스레드는 세 방식에서 각각 어떻게 쓰이는가

1차 · 수량 버전. 이 실험의 구현은 `v1-quantity` tag에 있다. 결과는 수량 재고 조건에서 유효하다.

- 상태: 확정
- 날짜: 2026-12-06
- 기준: [ADR 0012](../adr/0012-request-processing-model.md)의 "범위와 하지 않는 것", "관측 방법", "방식별 예측", "감수한 것", "완료 기준"

이 관측은 테스트가 아니라 절차다([작업 규칙](../../CLAUDE.md) 6절). 묶음 스크립트(`bundle.sh`, `pay.js`, `analyze.py`)와 기록 폴더는 `docs/review-notes/12-request-model/`에 있고 커밋하지 않는다. 소유자가 묶음을 돌렸고 Claude Code가 판독했다. 중간 검토자가 기록 폴더를 읽고 관측 창 1의 덤프 셋을 JSON에서 따로 세어 같은 수를 얻었다. 외부 검토자가 원본 JSON 덤프를 다시 세어 같은 수(20, 60, 0)를 얻었다. 이 문서의 시각은 Windows 시계의 한국 시각(+09:00)이다.

결론의 세기는 "이 조건의 한 번 관측에서 그랬다"까지다. 어느 방식이 빠른지, 어느 방식을 택할지는 결론 내지 않는다.

## 1. 질문

- "PG 응답을 기다리는 동안 요청을 맡은 스레드가 지금 방식, virtual thread, coroutine에서 각각 어떻게 쓰이는가."
- 처리량이나 지연의 비교에는 답하지 않는다. 방식마다 한 번씩, 세 건이다.

## 2. 실행

- 커밋 `8514dc8`의 작업 트리에서 돌렸다. 운영 코드, 테스트 코드, 설정 파일, 빌드 파일은 바꾸지 않았다. 방식과 조건은 모두 시작 인자로 주었다.
- 시각: 19:00:06 ~ 19:02:06. 순서는 지금 방식(19:00:08 ~ 19:01:00) → virtual thread(19:01:00 ~ 19:01:33) → coroutine(19:01:33 ~ 19:02:05). 마지막 줄은 `BUNDLE RESULT: ok (no prediction differences)`다.
- 묶음과 기록: `docs/review-notes/12-request-model/run-20261206-190006/`(묶음 출력 `bundle.txt`, 관측 창 요약 `windows.txt`, 방식별 폴더 `run-blocking/`, `run-virtual-thread/`, `run-coroutine/`)
- 조건
  - 모의 PG 응답 지연 10초(`--mock-pg.response-delay=10s`). 모의 PG는 virtual thread로 띄웠다(`--spring.threads.virtual.enabled=true`).
  - 동시 결제 60건. 열차 1에 선점 60건(사용자 60명, 1석씩)을 먼저 만든 뒤 k6 v2.4.0(가상 사용자 60, 사용자마다 1건)으로 한꺼번에 보냈다.
  - 예매 서버는 세 방식 모두 `--server.tomcat.threads.max=20`으로 띄웠다. 20은 관측용으로 정한 값이고 권고가 아니다.
  - 방식: 지금 방식 `--payment.start-model=blocking`, virtual thread `--spring.threads.virtual.enabled=true`, coroutine `--payment.start-model=coroutine`(단계 기록을 위해 `CoroutinePaymentService`만 DEBUG). virtual thread와 coroutine을 함께 켜지 않았다.
  - 공통: 비관적 락 방식, HTTP 구현, 만료 작업과 복구 작업은 껐다.
  - 데이터베이스: 측정용 `perf`(방식마다 `perf/reset.sql`로 초기화)와 모의 PG용 `req_pg`(`perf-pg` 안, 앞 실행에서 만든 것을 다시 씀, 방식마다 빈 상태 확인). 새 컨테이너는 만들지 않았다.
  - Java: `JAVA_HOME`의 java는 21이어서 후보에서 빠졌다. Gradle이 받아 둔 JDK 25.0.4를 썼다(덤프의 `runtimeVersion`도 25.0.4).
- 첫 실행 `run-20261206-184009`(동시 400건, 기본 상한 200)는 부하 장치 실패로 버렸다. 9절에 적는다.

## 3. 관측 창을 어떻게 정했나

- 고정 시각이 아니라 상태로 정했다. 약 0.5초 간격의 표본에 시작한 결제 수(k6 `START` 줄), 완료한 응답 수(`DONE` 줄 가운데 요청 실패 제외), 요청 실패 수, 모의 PG의 `APPROVED` 행 수, 예매 DB의 시도 수를 남겼다(`samples.txt`).
- 창 1: 60건이 시작됐고, 승인 행 수가 연속 두 표본에서 같고(0보다 큼), 시도 수와 승인 행 수가 같고, 완료가 0인 구간.
- 창 2: 완료가 늘어난 뒤(0 < 완료 < 60), 창 1 뒤에 승인 행이 새로 늘었고, 승인 행 수와 완료 수가 연속 두 표본에서 같고, 승인 행이 완료보다 많은 구간. 지금 방식의 다음 차례를 노린 창이다.
- 한 번의 관측은 스레드 덤프(`jcmd Thread.dump_to_file -format=json`) → 예매 DB 세션 → 모의 PG 연결 수 순서다. 네 관측 창 모두 관측 앞뒤 표본의 완료 수와 승인 행 수가 같아 섞인 표본(MIXED) 표시가 없다.

| 방식 | 창 | 시각 | 덤프 소요(ms) | 시작 | 완료 | 승인 행 |
|---|---|---|---|---|---|---|
| 지금 방식 | 1 | 19:00:27 | 133 | 60 | 0 | 20 |
| 지금 방식 | 2 | 19:00:37 | 126 | 60 | 20 | 40 |
| virtual thread | 1 | 19:01:19 | 142 | 60 | 0 | 60 |
| coroutine | 1 | 19:01:52 | 136 | 60 | 0 | 60 |

- virtual thread와 coroutine에서는 창 2가 서지 않았다. 승인 행이 창 1에서 이미 60이라 "새로 늘어난 승인 행"이 생길 수 없다.

## 4. 방식별 결과

### 지금 방식

- 창 1: Tomcat 플랫폼 작업 스레드(`http-nio-18080-exec-`) 20개가 모두 `WAITING`이고 모두 PG 대기 스택이다. 애플리케이션 프레임이 있는 스레드는 플랫폼 20개, virtual 0개다. 모의 PG 연결 20.
- 창 2: 같다. 작업 스레드 20개 `WAITING`, PG 대기 스택 20, 애플리케이션 프레임 20, 모의 PG 연결 20.
- 승인 행 수는 20 → 40 → 60으로 늘었다(표본 19:00:25.9, 19:00:35.2, 19:00:46.1). 완료는 0 → 20 → 40 → 60이었다.
- 응답 60건 모두 200. 지연 10초를 넣은 이 실행의 경과는 첫 `START`부터 마지막 `DONE`까지 30.4초(30,388ms), 요청 시간 중앙값 20.3초(20,332ms), 최대 30.4초.
- 이 구성의 동기 결제 경로에서는 PG 응답을 기다리는 요청 하나가 Tomcat 플랫폼 요청 스레드 하나를 점유했다. 따라서 설정한 요청 스레드 수 20이 동시 PG 대기 요청 수의 상한이었고, 두 관측 창 모두 그 상한에 도달했다.
- 예시 스택(창 1, `http-nio-18080-exec-1`, 위에서부터 줄임)

```
jdk.internal.misc.Unsafe.park
java.util.concurrent.locks.LockSupport.park
java.util.concurrent.CompletableFuture$Signaller.block
java.util.concurrent.ForkJoinPool.unmanagedBlock / managedBlock
java.util.concurrent.CompletableFuture.waitingGet / get
org.springframework.http.client.JdkClientHttpRequest.executeInternal(JdkClientHttpRequest.java:121)
org.springframework.web.client.DefaultRestClient$DefaultRequestBodyUriSpec.exchange
com.example.trainreservation.payment.HttpPaymentGateway.pay(HttpPaymentGateway.kt:68)
com.example.trainreservation.payment.PaymentService.requestPg(PaymentService.kt:53)
com.example.trainreservation.payment.PaymentService.start(PaymentService.kt:42)
com.example.trainreservation.web.BlockingPaymentController.startPayment$lambda$0(Controllers.kt:117)
```

### virtual thread

- 창 1: 요청 virtual thread(`tomcat-handler-`) 60개가 모두 `WAITING`이고 모두 PG 대기 스택이다. 애플리케이션 프레임이 있는 스레드는 virtual 60개, 플랫폼 0개다.
- `carrier` 항목이 있는 virtual thread는 0개다. carrier(`ForkJoinPool-1-worker-`) 32개는 모두 일거리 대기다(`WAITING` 31, `TIMED_WAITING` 1).
- Tomcat 플랫폼 작업 스레드(`http-nio-18080-exec-`)는 0개다. 시작 인자 `--server.tomcat.threads.max=20`은 이 방식의 요청 처리 스레드 수에 나타나지 않았다.
- 모의 PG 연결 60.
- 응답 60건 모두 200. 지연 10초를 넣은 이 실행의 경과는 10.35초(10,350ms), 요청 시간 중앙값 10.32초.
- 예시 스택(창 1, `tomcat-handler-145`, 위에서부터 줄임)

```
java.lang.VirtualThread.park
java.lang.System$1.parkVirtualThread
java.util.concurrent.locks.LockSupport.park
java.util.concurrent.CompletableFuture$Signaller.block
java.util.concurrent.ForkJoinPool.unmanagedBlock / managedBlock
java.util.concurrent.CompletableFuture.waitingGet / get
org.springframework.http.client.JdkClientHttpRequest.executeInternal(JdkClientHttpRequest.java:121)
org.springframework.web.client.DefaultRestClient$DefaultRequestBodyUriSpec.exchange
com.example.trainreservation.payment.HttpPaymentGateway.pay(HttpPaymentGateway.kt:68)
com.example.trainreservation.payment.PaymentService.requestPg(PaymentService.kt:53)
com.example.trainreservation.payment.PaymentService.start(PaymentService.kt:42)
com.example.trainreservation.web.BlockingPaymentController.startPayment$lambda$0(Controllers.kt:117)
```

### coroutine

- 창 1: 애플리케이션 프레임이 있는 스레드는 플랫폼과 virtual 모두 0개다. 그때 승인 행 60, 완료 0, 모의 PG 연결 60이다.
- Tomcat 플랫폼 작업 스레드 20개와 IO 디스패처 스레드(`DefaultDispatcher-worker-`) 70개는 모두 일거리 대기(`TIMED_WAITING`)다.
- PG 대기 스택(`JdkClientHttpRequest`)은 0개다. 이 경로는 그 클래스를 쓰지 않으므로 이 수는 판정에 쓰지 않았다.
- 응답 60건 모두 200. 지연 10초를 넣은 이 실행의 경과는 10.39초(10,391ms), 요청 시간 중앙값 10.36초.
- 단계별 스레드(`stages.txt`, 360줄, 60건 모두 여섯 단계)

| 단계 | 스레드 묶음 | 건수 |
|---|---|---|
| 저장 시작 | IO 디스패처 | 60 |
| 저장 끝 | IO 디스패처 | 60 |
| PG 호출 시작 | IO 디스패처 | 60 |
| PG 재개 | 공용 풀(`ForkJoinPool.commonPool-worker-`) | 60 |
| 결과 반영 시작 | IO 디스패처 | 60 |
| 결과 반영 끝 | IO 디스패처 | 60 |

- "PG 호출 시작"이 IO 디스패처 스레드에서 찍힌 것은 관측이다. 이유는 추론이다: Spring MVC가 suspend 핸들러를 `Dispatchers.Unconfined`로 시작하므로, 저장의 `withContext(Dispatchers.IO)`가 끝난 뒤 그 스레드에서 이어진다.
- "PG 재개"가 60건 모두 공용 풀 스레드였던 것은 관측이다. 이유는 소스 근거의 추론이다: JDK `HttpClientImpl.java` 1027~1032행에서 실행기가 있을 때 응답 future의 완료를 `whenCompleteAsync(…, ASYNC_POOL)`로 넘긴다. 재개 뒤 결과 반영은 `withContext(NonCancellable + Dispatchers.IO)`로 다시 IO 디스패처로 옮겨졌다(관측).

### 공통

- 관측 창마다 그 한 표본에서 예매 DB 세션(`train-reservation`) 10개가 모두 `idle`(`Client`/`ClientRead`)이었다. PG 대기 내내 그랬다는 뜻은 아니다.
- 응답 60건 모두 200(세 방식).
- 정합성(세 방식 모두): 시도 60건 `SUCCEEDED`, 열차 1의 선점 60건 `CONFIRMED`, 예약 60건, 모의 PG 승인 60행 모두 `approval_count` 1(승인 효과 60회), `perf/invariants.sql` 위반 0건.
- `jdk.VirtualThreadPinned` 이벤트는 세 방식 모두 0건(`default.jfc`의 문턱 20ms에서 기록된 것).
- `app.log`와 `mock-pg.log`의 ERROR 줄 0(세 방식). `app.log`의 WARN 줄도 0.
- 부하 전 기준 관측에서는 세 방식 모두 애플리케이션 프레임이 있는 스레드와 PG 대기 스택이 0개였다.

## 5. 예측과의 대조

ADR 0012 "방식별 예측"과 묶음의 자동 대조가 모두 맞았다(`PREDICTION-DIFF` 없음).

- 지금 방식: 예측은 애플리케이션 프레임이 있는 플랫폼 스레드 1~20, virtual 0, PG 대기 스택 플랫폼 1~20. 관측은 플랫폼 20, virtual 0, PG 대기 20. 여러 차례(세 차례)에 걸쳐 처리됐다(예상, 판정에 쓰지 않음).
- virtual thread: 예측은 애플리케이션 프레임이 있는 virtual thread 20 초과, 플랫폼 0, 고정 이벤트 0. 관측은 virtual 60, 플랫폼 0, 고정 이벤트 0.
- coroutine: 예측은 애플리케이션 프레임이 있는 스레드 0이고 그때 승인 행 > 완료, 저장과 결과 반영은 IO 디스패처. 관측은 0, 승인 60 > 완료 0, 저장과 결과 반영 모두 IO 디스패처. PG 재개 스레드는 예측하지 않았고 관측값은 공용 풀이다.
- 공통: 관측 창의 표본에 `idle in transaction` 없음, 응답 60건 모두 200, 정합성 다섯 항목. 모두 맞았다.

## 6. 부수 관측 (판정 근거가 아니다)

- HTTP 클라이언트 작업 스레드(`HttpClient-N-Worker-`) 수: 지금 방식 창 1에서 22(창 2에서 23), virtual thread 52, coroutine 59. 모두 일거리 대기였다. 원인은 단정하지 않는다.
- coroutine의 IO 디스패처 스레드는 창 1에서 70개였다. 원인은 단정하지 않는다.
- 지금 방식 창 2에는 공용 풀 스레드 20개(`WAITING` 19, `TIMED_WAITING` 1, 일거리 대기)가 있었고 창 1에는 없었다. 원인은 단정하지 않는다.
- 모의 PG 연결 수(예매 서버 → 모의 PG의 `ESTABLISHED`): 지금 방식 20(창 1·2), virtual thread 60, coroutine 60. 보조 관측이다.
- 지연 10초를 넣은 이 실행의 경과: 지금 방식 30.4초, virtual thread 10.35초, coroutine 10.39초. 상한 20은 관측용으로 정한 값이므로 이 수를 방식의 속도 비교로 쓰지 않는다. 기본 상한 200에서의 처리 능력이나 virtual thread와 coroutine 사이의 속도 우열을 추정할 근거는 없다.
- 덤프 하나를 쓰는 데 126~142ms가 걸렸다.

## 7. 판정

- 이 조건의 한 번 관측에서, PG 응답을 기다리는 동안
  - 지금 방식: 이 구성의 동기 결제 경로에서는 PG 응답을 기다리는 요청 하나가 Tomcat 플랫폼 요청 스레드 하나를 점유했다. 따라서 설정한 요청 스레드 수 20이 동시 PG 대기 요청 수의 상한이었고, 두 관측 창 모두 그 상한에 도달했다.
  - virtual thread: 요청 virtual thread가 같은 대기 스택에서 기다렸고, carrier에 올라 있는 것은 없었다.
  - coroutine: coroutine 방식에서는 PG 응답을 기다리는 동안 요청마다 스레드 하나를 붙잡아 두지 않았다. 근거는 넷이다.
    - 덤프 전후의 표본에서 승인 60·완료 0이 유지됐다(창 1, MIXED 없음).
    - 모의 PG 연결이 60이었다.
    - 그 덤프에서 애플리케이션 프레임이 있는 스레드와 동기 PG 대기 스택(`JdkClientHttpRequest`)이 0개였다.
    - 60건 모두 여섯 단계의 단계 로그가 있다(360줄).
- 방식의 선택은 결론 내지 않는다(ADR 0012).

## 8. ADR 0012 완료 기준 대조

모두 충족했다.

- 12-1
  - 기본 설정에서 기존 테스트가 고치지 않은 채 모두 통과한다: 충족. 로드맵 12-1 기록(`8d3ee6f`), 보완 `88d0d8b` 뒤에도 `./gradlew build` 통과(33개 클래스, 717건, 실패 0).
  - 새 테스트 둘(세 사례)이 통과하고 세 사례 모두 의도한 이유로 먼저 실패했다: 충족. 로드맵 12-1 기록(먼저 실패한 이유 셋).
  - 의존성 해석 버전을 기록했다: 충족. 로드맵 12-1 기록(kotlinx-coroutines 1.11.0, reactor-core 3.9.0).
  - 명세 11절 M7 줄, 명세 13절의 비동기 요청 제한 시간, 작업 규칙 6절이 승인대로 고쳐져 있다: 충족. 커밋 `8d3ee6f`.
- 12-2
  - 소유자가 묶음을 실행했고 `BUNDLE RESULT`와 기록 폴더가 있다: 충족. 2절.
  - 세 방식 각각의 관측 창 스레드 묶음별 수와 상태, 요청 스택: 충족. 4절(지금 방식과 virtual thread는 예시 스택, coroutine은 애플리케이션 프레임 0).
  - DB 세션 상태: 충족. 4절 "공통".
  - 모의 PG 연결 수(보조): 충족. 4절, 6절.
  - 60건의 경과 시간과 응답 코드 분포: 충족. 4절.
  - 정합성 다섯 항목: 충족. 4절 "공통".
  - coroutine 방식의 단계별 스레드: 충족. 4절 표.
  - 예측과 다른 점을 표시한 기록: 충족. 다른 점이 없었다(`BUNDLE RESULT: ok (no prediction differences)`, 5절).
- 12-3
  - 실험 9에 결과, 예측과의 대조, 한계("어느 방식이 빠른지, 어느 방식을 택할지는 결론 내지 않는다" 포함)가 있다: 충족. 머리, 4·5·7·9절.
  - 로드맵 12단계에 기록이 있다: 충족. 로드맵 12-1·12-2·12-3.
  - 만든 데이터베이스 `req_pg`의 이름을 보고했고, 지우는 것은 소유자 승인 뒤에 했다: 충족. 10절.
- 0007의 상태 표시와 변경 이력 한 줄, ADR 목록: 충족. 커밋 `037935a`.

## 9. 한계

- 방식마다 한 번의 관측이다. 반복 측정, 처리량과 지연의 비교는 하지 않았다.
- 조건은 동시 60건, 예매 서버 Tomcat 상한 20이다. 기본 상한 200과 동시 400건은 관측하지 않았다.
- 첫 실행 `run-20261206-184009`(동시 400건, 기본 상한)는 부하 장치 실패로 버렸다. 확인한 사실은 "k6에서 예매 서버로 연결할 때 400건 가운데 292건이 거절됐다"까지다(닿은 108건은 정합성이 맞았다). Tomcat 연결 대기열(기본 100)이 원인이라는 것은 추론이다. 그 폴더는 지우지 않았다.
- 관측하거나 시험하지 않은 것
  - 취소 경계(결과를 넘겨받기 전의 취소, 반영 뒤 응답만 전달되지 않는 경우)
  - `cancel(true)`가 교환에 전달되는지
  - 클라이언트 끊김
  - 비동기 요청 제한 시간(70초) 경로
  - virtual thread의 스케줄러 차이(만료 작업과 복구 작업을 끄고 관측했다)
- kotlinx 1.11.0 소스는 읽지 않았다. 대기 쪽의 취소가 원래 future를 끝내지 않는다는 것은 1.11.0 바이너리와 공개 문서로 확인했다.
- 환경: Windows 로컬, 모의 PG는 virtual thread로 띄웠다, 선점 생성은 비관적 락 방식, 만료와 복구 작업은 껐다.
- carrier 고정 0건은 `default.jfc`의 문턱 20ms에서 기록된 이벤트가 0건이라는 뜻이다. 그보다 짧은 고정은 기록되지 않는다.
- coroutine은 스레드 덤프에 나오지 않는다(디버그 모듈을 더하지 않았다). coroutine 방식의 근거는 애플리케이션 프레임이 있는 스레드의 수, 단계 로그의 스레드 이름, 보조로 모의 PG 연결 수다.
- DB 세션과 스레드 상태는 관측 창의 한 표본이다. 창 밖의 상태는 보지 않았다.
- 덤프는 그 순간의 요청별 스레드 점유를 보여 준다. 세 방식 모두에 해당한다. coroutine에서도 HTTP I/O와 재개에는 스레드가 쓰인다. virtual thread 방식에서 carrier 32개가 쉬고 있던 것은 그 표본의 상태다.
- 지금 방식에서 아직 승인되지 않은 나머지 요청이 어느 대기열에 있었는지는 관측하지 않았다.
- 관측은 커밋 `8514dc8`의 코드로 했다. 그 뒤 `HttpPaymentGateway.payAwait`의 두 곳(타이머 시작점, 응답 문자셋)을 고쳤고(`88d0d8b`) 다시 관측하지 않았다. PG를 기다리는 방식은 바꾸지 않았다.

## 10. 만든 데이터베이스

- `req_pg`(`perf-pg` 안, 모의 PG용)는 12-2 첫 실행에서 만들고 두 실행에서 썼다.
- 소유자 승인 뒤 지웠다. Claude Code의 정리 보고에 따르면, 2026-12-06 19:22:56에 `req_pg`에 붙은 세션이 0건임을 확인하고 `DROP DATABASE req_pg`를 실행했으며, 19:23:05에 `pg_database`에 그 이름이 없음을 확인했다(남은 이름: `perf`, `postgres`, `template0`, `template1`).
- 측정용 `perf` 데이터베이스, 컨테이너, 볼륨, 기록 폴더(`run-20261206-184009`, `run-20261206-190006`)는 건드리지 않았다.
