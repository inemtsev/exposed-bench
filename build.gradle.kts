plugins {
    kotlin("jvm") version "2.3.20"
    application
    id("me.champeau.jmh") version "0.7.2"
    idea
}

group = "dev.codingfactory"
version = "0.1.0"

repositories {
    // mavenLocal first so branch builds published via `./gradlew publishToMavenLocal` win over Central.
    mavenLocal()
    mavenCentral()
}

// Override per A/B side, e.g. -PexposedVersion=1.3.0-cachearray vs -PexposedVersion=1.3.0-main.
val exposedVersion = (findProperty("exposedVersion") as String?) ?: "1.3.0-cachearray"
val ktorVersion = "2.3.12"
val coroutinesVersion = "1.11.0"
val hikariVersion = "5.1.0"
val postgresqlVersion = "42.7.11"
val jmhVersion = "1.37"
val slf4jVersion = "2.0.9"

dependencies {
    // Exposed ORM
    implementation("org.jetbrains.exposed:exposed-core:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-dao:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-jdbc:$exposedVersion")

    // PostgreSQL JDBC driver
    implementation("org.postgresql:postgresql:$postgresqlVersion")

    // Connection pool
    implementation("com.zaxxer:HikariCP:$hikariVersion")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")

    // Ktor Netty
    implementation("io.ktor:ktor-server-netty:$ktorVersion")
    implementation("io.ktor:ktor-server-core:$ktorVersion")

    // Logging
    implementation("org.slf4j:slf4j-simple:$slf4jVersion")

    // JMH
    jmh("org.openjdk.jmh:jmh-core:$jmhVersion")
    jmh("org.openjdk.jmh:jmh-generator-bytecode:$jmhVersion")
    jmh("org.postgresql:postgresql:$postgresqlVersion")
    jmh("com.zaxxer:HikariCP:$hikariVersion")
    jmh("org.jetbrains.exposed:exposed-core:$exposedVersion")
    jmh("org.jetbrains.exposed:exposed-dao:$exposedVersion")
    jmh("org.jetbrains.exposed:exposed-jdbc:$exposedVersion")
    jmh("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
    jmh("org.slf4j:slf4j-simple:$slf4jVersion")
}

application {
    mainClass.set("AppKt")
}

kotlin {
    jvmToolchain(21)
}

jmh {
    // Narrow with -PjmhInclude=ResultRowCache to run a single benchmark class without editing this file.
    includes.add((findProperty("jmhInclude") as String?)?.let { ".*$it.*" } ?: ".*Benchmark.*")
    fork.set(1)
    warmupIterations.set(2)
    iterations.set(3)
    // Cap per-iteration wall time so the parameter matrix stays a few minutes, not ~45.
    warmup.set("1s")
    timeOnIteration.set("1s")
    benchmarkMode.addAll(listOf("Throughput", "AverageTime"))
    // Run JMH's gc profiler automatically so every result includes allocation rate
    // (gc.alloc.rate.norm, bytes/op) without needing extra command-line flags.
    profilers.add("gc")
    resultsFile.set(project.file("${project.layout.buildDirectory.get()}/results/jmh/results.txt"))
    resultFormat.set("TEXT")
    jvmArgsAppend.add("-Xmx2g")
    jvmArgsAppend.add("-XX:+UseG1GC")
}
