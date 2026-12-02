// 플러그인 버전은 루트 build.gradle.kts에 적은 것을 쓴다. 두 모듈의 Spring Boot 버전을 같게 두기 위해서다(ADR 0006).
plugins {
	java
	id("org.springframework.boot")
	id("io.spring.dependency-management")
}

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

repositories {
	mavenCentral()
}

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	// JdbcTemplate을 직접 쓰므로 적는다(작업 규칙 7절). flyway starter도 끌어오지만 그 구성에 기대지 않는다.
	implementation("org.springframework.boot:spring-boot-starter-jdbc")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.flywaydb:flyway-database-postgresql")
	runtimeOnly("org.postgresql:postgresql")
}

// 예매 서버의 테스트가 이 이름으로 찾아 컨테이너에 복사한다(루트 build.gradle.kts의 test 작업).
tasks.bootJar {
	archiveFileName = "mock-pg.jar"
}
