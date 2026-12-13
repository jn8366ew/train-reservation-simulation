package com.example.trainreservation.support.container

import com.example.trainreservation.support.clock.TestClockConfiguration
import com.example.trainreservation.support.invariant.InvariantCheck
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.context.DynamicPropertyRegistrar
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile

// HTTP 구현의 테스트가 TestcontainersConfiguration 대신 쓰는 설정이다(ADR 0006).
// 예매 서버 DB, 모의 PG, 모의 PG의 DB를 한 설정에 두어 수명을 같게 한다.
// 예매 서버 DB만 새로 뜨면 DB 시퀀스로 만든 시도 ID가 모의 PG에 남은 기록과 겹치기 때문이다.
// 시계와 공용 검사도 여기서 가져온다. HTTP 테스트 클래스들이 이 설정 하나만 가져오면 컨텍스트와 컨테이너를 나눠 쓴다.
@TestConfiguration(proxyBeanMethods = false)
@Import(TestClockConfiguration::class, InvariantCheck::class)
class MockPgContainersConfiguration {

    @Bean
    @ServiceConnection
    fun postgresContainer(): PostgreSQLContainer = PostgreSQLContainer(DockerImageName.parse("postgres:18"))

    @Bean
    fun mockPgNetwork(): Network = Network.newNetwork()

    // DB 이름을 예매 서버 DB와 다르게 둔다. 모의 PG가 다른 DB 빈을 받으면 접속이 실패해 바로 드러난다.
    @Bean
    fun mockPgDatabase(mockPgNetwork: Network): PostgreSQLContainer =
        PostgreSQLContainer(DockerImageName.parse("postgres:18"))
            .withDatabaseName(MOCK_PG_DATABASE_NAME)
            .withNetwork(mockPgNetwork)
            .withNetworkAliases(MOCK_PG_DATABASE_HOST)

    @Bean
    fun mockPgContainer(
        mockPgNetwork: Network,
        // PostgreSQL 컨테이너 빈이 둘이라 타입만으로는 정해지지 않는다. 인자 이름에 기대지 않고 빈 이름으로 고른다.
        @Qualifier("mockPgDatabase") mockPgDatabase: PostgreSQLContainer,
    ): GenericContainer<*> {
        val jar = checkNotNull(System.getProperty("mockPg.jar")) {
            "모의 PG 실행 파일 경로(시스템 속성 mockPg.jar)가 없다. Gradle의 test 작업으로 실행한다."
        }
        return GenericContainer(DockerImageName.parse("eclipse-temurin:25-jre"))
            .withNetwork(mockPgNetwork)
            .withCopyFileToContainer(MountableFile.forHostPath(jar), "/mock-pg.jar")
            .withCommand("java", "-jar", "/mock-pg.jar")
            .withEnv(
                "SPRING_DATASOURCE_URL",
                "jdbc:postgresql://$MOCK_PG_DATABASE_HOST:5432/${mockPgDatabase.databaseName}",
            )
            .withEnv("SPRING_DATASOURCE_USERNAME", mockPgDatabase.username)
            .withEnv("SPRING_DATASOURCE_PASSWORD", mockPgDatabase.password)
            .withExposedPorts(MOCK_PG_PORT)
            // 모의 PG는 뜨자마자 DB에 연결한다. 빈 생성 순서가 아니라 컨테이너 사이의 의존으로 시작 순서를 정한다.
            .dependsOn(mockPgDatabase)
            // 상태 확인용 의존성을 더하지 않으려고 시작 완료 로그를 기다린다.
            .waitingFor(Wait.forLogMessage(".*Started MockPgApplication.*\\n", 1))
    }

    // HTTP 구현이 부를 모의 PG 주소다. 호스트 쪽 포트는 컨테이너가 뜬 뒤에 정해지므로 설정 파일에 적을 수 없다.
    @Bean
    fun mockPgBaseUrl(@Qualifier("mockPgContainer") mockPgContainer: GenericContainer<*>): DynamicPropertyRegistrar =
        DynamicPropertyRegistrar { registry ->
            registry.add("payment.http.base-url") {
                "http://${mockPgContainer.host}:${mockPgContainer.getMappedPort(MOCK_PG_PORT)}"
            }
        }

    companion object {
        const val MOCK_PG_DATABASE_NAME = "mock_pg"
        const val MOCK_PG_DATABASE_HOST = "mock-pg-db"
        const val MOCK_PG_PORT = 8080
    }
}
