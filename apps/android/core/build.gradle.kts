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
    api("com.squareup.okhttp3:okhttp-jvm:5.5.1")
    compileOnly("org.json:json:20261213") // part of Android itself
    testImplementation("org.json:json:20261213")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    inputs.file("../../../docs/protocol-vectors.json")
    testLogging { events("passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
