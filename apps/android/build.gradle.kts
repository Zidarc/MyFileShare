buildscript {
    repositories { google(); mavenCentral() }
    // The Android plugin has built-in Kotlin; this keeps it on the same version as the Compose compiler below.
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21") }
}
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
