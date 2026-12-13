import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Release signing is optional, so a fresh clone builds without any setup. To sign with your own
// key, add signing.storeFile, signing.storePassword, signing.keyAlias and signing.keyPassword to
// local.properties (git-ignored). Without them every build is signed with the Android debug key.
val releaseStoreFile = localProps.getProperty("signing.storeFile")?.let { rootProject.file(it) }
val hasReleaseSigning = releaseStoreFile?.exists() == true

android {
    namespace = "io.github.joroizin.callrecorder"
    // The minor version is needed: Compose 1.13 requires 37.1 or later.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "io.github.joroizin.callrecorder"
        minSdk = 31
        targetSdk = 36
        versionCode = 10
        versionName = "1.6-fork.3-test"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = localProps.getProperty("signing.storePassword")
                keyAlias = localProps.getProperty("signing.keyAlias")
                keyPassword = localProps.getProperty("signing.keyPassword")
            }
        }
    }

    // One key for every build type, so a debug build installs over a release build and back.
    val appSigning = signingConfigs.getByName(if (hasReleaseSigning) "release" else "debug")

    buildTypes {
        debug {
            signingConfig = appSigning
        }
        release {
            // Not debuggable: recordings in app-private storage can't be pulled with `run-as`.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = appSigning
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // The interface between the app and the optional Shizuku capture service.
        aidl = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    // Leave out the encrypted dependency metadata that AGP adds to the APK signing block. Only
    // Google can read it, so it is of no use outside Google Play.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    // Optional "direct capture" mode only. Talks to the Shizuku app over binder; no network.
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    testImplementation(libs.junit)
    testImplementation("org.json:json:20250517") // JVM implementation for release catalog tests.
}
