// The phone's half of the protocol, in plain Kotlin so it can be tested on a computer without an emulator.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }

dependencies {
    api("com.squareup.okhttp3:okhttp:5.5.1")
    compileOnly("org.json:json:20261213") // part of Android itself
    testImplementation("org.json:json:20261213")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    systemProperty("junit.jupiter.execution.parallel.enabled", true)
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    inputs.file("../../../docs/protocol-vectors.json")
    for (name in listOf("MFS_HUB", "MFS_DEVICE")) inputs.property(name, System.getenv(name) ?: "") // see InteropTest
    testLogging { events("passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
