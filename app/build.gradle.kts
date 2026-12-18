import java.util.Properties

plugins {
    id("com.android.application")
}

// The SmartSpectra API key is read from (in order):
//   1. local.properties  ->  smartspectra.apiKey=YOUR_KEY   (git-ignored)
//   2. environment       ->  SMARTSPECTRA_API_KEY
// It is never committed to the repository.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val apiKey: String = localProps.getProperty("smartspectra.apiKey")
    ?: System.getenv("SMARTSPECTRA_API_KEY")
    ?: ""

fun String.asBuildConfigString(): String =
    replace("\\", "\\\\").replace("\"", "\\\"")

extensions.configure<com.android.build.api.dsl.ApplicationExtension>("android") {
    namespace = "com.msaluck.pokerface"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.msaluck.pokerface"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("String", "SMARTSPECTRA_API_KEY", "\"${apiKey.asBuildConfigString()}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Debug signing so `assembleRelease` produces an installable demo APK.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.presagetech:smartspectra:3.5.0")

    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.camera:camera-view:1.6.0")
    implementation("androidx.camera:camera-lifecycle:1.6.0")
    implementation("androidx.camera:camera-camera2:1.6.0")
    implementation("com.google.android.material:material:1.13.0")

    testImplementation("junit:junit:4.13.2")
}
