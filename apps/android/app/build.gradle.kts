import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.zidarc.myfileshare"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.zidarc.myfileshare"
        minSdk = 29
        targetSdk = 36 // 37 asks before using the local network
        versionCode = 1
        versionName = "1.0.0"
    }

    // Google Play Protect blocks downloaded apps that contain an accessibility service, and automatic copying needs one.
    flavorDimensions += "copying"
    productFlavors {
        create("web") { dimension = "copying" } // for the website
        create("full") { dimension = "copying"; isDefault = true } // for installing from the laptop with a cable
    }

    // Release signing key: apps/android/keystore.properties (storeFile, storePassword, keyAlias, keyPassword), never committed.
    // Without it a release build is signed with the debug key, so it can still be tried.
    val keys = rootProject.file("keystore.properties")
    if (keys.exists()) {
        val k = Properties().apply { keys.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = rootProject.file(k.getProperty("storeFile"))
            storePassword = k.getProperty("storePassword")
            keyAlias = k.getProperty("keyAlias")
            keyPassword = k.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" } // next to a real installation instead of in its place
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    testImplementation(kotlin("test-junit"))
}
