plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.spring") version "2.4.21"
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
    kotlin("plugin.jpa") version "2.4.21"
    id("org.jlleitschuh.gradle.ktlint") version "15.0.1"
}

group = "com.example"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // ADR 0012: 결제 시작의 coroutine 경로. reactor 쪽은 Spring MVC가 suspend 핸들러를 Mono로 감쌀 때 쓴다. 버전은 Spring Boot BOM이 정한다.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor")
    implementation("tools.jackson.module:jackson-module-kotlin")
    runtimeOnly("org.postgresql:postgresql")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
    testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xemit-jvm-type-annotations")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// 플러그인 기본 엔진 버전은 플러그인 패치 버전에 따라 바뀔 수 있어 고정한다.
ktlint {
    version = "1.8.0"
}

// dependency-management 플러그인은 Spring Boot BOM의 kotlin.version(2.4.21)을 모든 configuration에 적용하고
// 특정 configuration을 빼는 설정이 없다. ktlint 1.8.0은 자신이 요구한 Kotlin 컴파일러(2.2.21)에서만 초기화되므로,
// ktlint 전용 configuration에서만 Kotlin 의존성을 ktlint가 요청한 버전으로 되돌린다.
// 이 규칙은 BOM 규칙보다 뒤에 등록되어야 이긴다.
val ktlintConfigurations = setOf("ktlint", "ktlintRuleset", "ktlintReporter", "ktlintBaselineReporter")
configurations.matching { it.name in ktlintConfigurations }.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin") {
            useVersion(requested.version!!)
            because("ktlint 엔진은 자신이 요구한 Kotlin 컴파일러 버전에서만 동작한다")
        }
    }
}

// HTTP 구현의 테스트는 모의 PG 실행 파일을 컨테이너에 복사해 띄운다(ADR 0006).
// 두 모듈은 클래스 경로로 잇지 않고 작업 순서로만 잇는다. 파일을 입력으로 두어 모의 PG가 바뀌면 테스트가 다시 돈다.
val mockPgJar = layout.projectDirectory.file("mock-pg/build/libs/mock-pg.jar")

tasks.test {
    dependsOn(":mock-pg:bootJar")
    inputs.file(mockPgJar).withPropertyName("mockPgJar").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("mockPg.jar", mockPgJar.asFile.absolutePath)
}
